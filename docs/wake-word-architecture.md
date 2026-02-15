# Wake Word Module Architecture — Bob's Research

**Source**: Bob (Board), 2026-02-13
**Status**: Reference architecture for Task 8 (Wake Word Integration)
**Decision**: Option B (custom DIY) for long-term. Porcupine rejected (too expensive at scale).

---

## Hard Reality

True "always-on" hotword like Siri/Hey Google uses the DSP — not available to third-party apps. We do software hotword detection while the mic is open.

- **Android**: Foreground service (visible notification) for continuous capture. Required.
- **iOS**: Audio background mode. App Store policy risk if it looks like "always listening" without a user-facing audio use-case.

---

## Architecture (fast + battery-friendly)

### 1) Audio Capture
- 16,000 Hz, mono, 16-bit PCM
- Process in 10 ms hops (160 samples) with a 20–30 ms window

### 2) Cheap Gating Before ML (saves most battery)
Run these BEFORE the neural net:
- **Energy gate** (RMS in dBFS): skip frames under threshold
- Optional: tiny VAD (voice activity detector) or spectral flatness gate
- This keeps ML inference from running constantly in silence/noise

### 3) Features: MFCC (lightweight, standard)
- 40 mel bands → 13 MFCC (or 20)
- Stack ~1 second of frames: e.g. 99 hops @ 10 ms → ~1s context

### 4) Tiny Keyword Model (int8)
- Small CNN/DS-CNN (depthwise separable) or CRNN
- Quantized INT8 (TFLite / CoreML)
- Target size: 30–200 KB

### 5) Smoothing + Trigger Logic
- Maintain rolling probabilities
- Trigger when: `avg_prob(last_N) > threshold`
- Not in a refractory cooldown (e.g. 1.5s)

---

## Shared Core API (platform-agnostic)

```
WakeWordEngine
  - start()
  - stop()
  - setSensitivity(0..1)
  - onDetected(callback)

Internals:
  RingBuffer<int16> audio
  Gating (RMS/VAD)
  MFCC extractor
  Int8 model inference
  Smoothing + refractory
```

---

## Android Implementation: ForegroundService

### Manifest
```xml
<uses-permission android:name="android.permission.RECORD_AUDIO"/>
<uses-permission android:name="android.permission.FOREGROUND_SERVICE"/>
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_MICROPHONE"/>

<application>
  <service
    android:name=".WakeWordService"
    android:exported="false"
    android:foregroundServiceType="microphone" />
</application>
```

### WakeWordService (AudioRecord + worker thread)
```kotlin
class WakeWordService : Service() {
    private val engine = WakeWordEngineCore(
        sampleRate = 16000,
        onWake = { /* emit notification/broadcast */ }
    )
    private var audioRecord: AudioRecord? = null
    private var audioThread: Thread? = null
    @Volatile private var running = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(1001, buildNotification())
        startCapture()
        return START_STICKY
    }

    private fun startCapture() {
        val sr = 16000
        val minBuf = AudioRecord.getMinBufferSize(
            sr,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val bufSize = maxOf(minBuf, sr / 2) // ~0.5s buffer
        // ... continuous capture loop feeding engine
    }
}
```

---

## Key Design Decisions

| Decision | Choice | Reason |
|----------|--------|--------|
| Engine | Custom (Option B) | Porcupine too expensive at scale |
| Model format | TFLite INT8 | Small, fast, Android-native |
| Gating | Energy + optional VAD | Battery optimization — don't run ML on silence |
| Features | MFCC (13-20 coefficients) | Lightweight, proven for keyword spotting |
| Android capture | ForegroundService | Required for continuous mic access |
| Trigger | Rolling avg + refractory | Prevents double-fires, smooths noise |

---

## Training (Future — Bob's Desktop with 4070 Ti)

Custom "Hey Jack" model training:
- Collect positive samples (Bob saying "Hey Jack" in various conditions)
- Negative samples (ambient noise, similar-sounding phrases)
- Train small DS-CNN on desktop GPU
- Export to TFLite INT8
- Deploy to app

---

## Android: AudioRecord Capture (Reference Implementation)

```kotlin
private fun startCapture() {
    val sr = 16000
    val minBuf = AudioRecord.getMinBufferSize(
        sr,
        AudioFormat.CHANNEL_IN_MONO,
        AudioFormat.ENCODING_PCM_16BIT
    )
    val bufSize = maxOf(minBuf, sr / 2) // ~0.5s buffer

    val record = AudioRecord.Builder()
        .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
        .setAudioFormat(
            AudioFormat.Builder()
                .setSampleRate(sr)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .build()
        )
        .setBufferSizeInBytes(bufSize)
        .build()

    audioRecord = record
    running = true
    record.startRecording()

    audioThread = Thread {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO)
        val pcm = ShortArray(1600) // 100ms chunks @ 16k
        while (running) {
            val n = record.read(pcm, 0, pcm.size, AudioRecord.READ_BLOCKING)
            if (n > 0) engine.pushPcm16(pcm, n)
        }
    }.also { it.start() }
}

override fun onDestroy() {
    running = false
    audioThread?.join(300)
    audioRecord?.stop()
    audioRecord?.release()
    audioRecord = null
    engine.close()
    super.onDestroy()
}

override fun onBind(intent: Intent?) = null
```

### Android Battery Tips
- Use `VOICE_RECOGNITION` source (cleaner path, sometimes DSP improvements)
- Run inference only when RMS gate says "speech-likely"
- Prefer int8 TFLite with **XNNPACK** delegate
- Keep chunk sizes ~20–100ms to avoid wakeups too frequently

---

## iOS: AVAudioEngine Capture (Reference Implementation)

```swift
import AVFoundation

final class WakeWordListener {
    private let engine = AVAudioEngine()
    private let session = AVAudioSession.sharedInstance()
    private let core = WakeWordEngineCore(sampleRate: 16000) {
        // onWake callback
        print("Wake word detected")
    }
    private let targetFormat = AVAudioFormat(
        commonFormat: .pcmFormatInt16,
        sampleRate: 16000,
        channels: 1,
        interleaved: true
    )!

    func start() throws {
        try session.setCategory(.playAndRecord,
                                mode: .measurement,
                                options: [.duckOthers, .allowBluetooth])
        try session.setActive(true)

        let input = engine.inputNode
        let inputFormat = input.outputFormat(forBus: 0)

        input.installTap(onBus: 0, bufferSize: 1024, format: inputFormat) {
            [weak self] buffer, _ in
            guard let self else { return }
            // Convert to 16k mono int16
            guard let pcm16 = self.convertTo16kMonoInt16(
                buffer: buffer, from: inputFormat
            ) else { return }
            self.core.pushPcm16(pcm16)
        }

        engine.prepare()
        try engine.start()
    }

    func stop() {
        engine.inputNode.removeTap(onBus: 0)
        engine.stop()
        try? session.setActive(false)
        core.close()
    }

    private func convertTo16kMonoInt16(
        buffer: AVAudioPCMBuffer,
        from format: AVAudioFormat
    ) -> [Int16]? {
        guard let converter = AVAudioConverter(
            from: format, to: targetFormat
        ) else { return nil }

        let outCapacity = AVAudioFrameCount(
            Double(buffer.frameLength) * 16000.0 / format.sampleRate
        ) + 1
        guard let outBuffer = AVAudioPCMBuffer(
            pcmFormat: targetFormat,
            frameCapacity: outCapacity
        ) else { return nil }

        var error: NSError?
        converter.convert(to: outBuffer, error: &error) { _, outStatus in
            outStatus.pointee = .haveData
            return buffer
        }
        if error != nil { return nil }

        let count = Int(outBuffer.frameLength)
        guard let ptr = outBuffer.int16ChannelData?[0] else { return nil }
        return Array(UnsafeBufferPointer(start: ptr, count: count))
    }
}
```

### iOS Constraints
- Background mic requires Audio background mode (`UIBackgroundModes: audio`)
- App Store policy risk if app appears to "always listen" without user-facing audio use-case
- `AVAudioSession.setCategory(.playAndRecord, mode: .measurement)` — measurement mode gives cleanest signal
- `.duckOthers` + `.allowBluetooth` — handles earbuds and other audio sources

---

---

## Core Engine: Gating + MFCC + Int8 Inference + Trigger

Can be implemented in:
- Kotlin (pure) or Swift (pure)
- **Best: C++ core compiled for both** (JNI + Swift bridging) — max speed & consistency

### Constants
```
SR              = 16000
HOP             = 160 samples (10ms)
WIN             = 400 samples (25ms)
N_MELS          = 40
N_MFCC          = 13
CONTEXT_FRAMES  = 99 (~1s)
SMOOTH_N        = 8
THRESH          = sensitivity-mapped (e.g. 0.6..0.9)
REFRACT_MS      = 1500
```

### State
```
ringBufferPcm
mfccFrameQueue[CONTEXT_FRAMES]
probQueue[SMOOTH_N]
lastTriggerTimeMs
```

### Core Logic (language-neutral pseudocode)
```
pushPcm16(pcm):
    append pcm to ringBuffer
    while ringBuffer has >= WIN:
        frame = ringBuffer.peek(WIN)
        ringBuffer.discard(HOP)
        if rmsDb(frame) < gateDb:
            continue
        mfcc = computeMFCC(frame)
        push mfcc into mfccFrameQueue
        if mfccFrameQueue full:
            x = stack(mfccFrameQueue)  // shape [CONTEXT_FRAMES, N_MFCC]
            p = modelInferInt8(x)      // wakeword probability
            probQueue.push(p)
            if avg(probQueue) > THRESH and now-lastTriggerTimeMs > REFRACT_MS:
                lastTriggerTimeMs = now
                onWake()
```

### Why This Is Battery-Efficient
- Most frames dropped by RMS gate (silence/noise never hits ML)
- ML runs only when "speech-like" audio detected
- Model is tiny + int8 quantized
- No full speech recognition — KWS is orders of magnitude cheaper

---

## Model Deployment

### Fastest Path (single model file for both platforms)
1. Train in TensorFlow
2. Export to TFLite int8
3. **Android**: TFLite Interpreter (native)
4. **iOS**: TFLite Swift (ship same `.tflite` file) or convert to CoreML (optional)

### What's Needed to Ship
1. A trained wake word model (`wakeword.tflite`, int8) — 30-200 KB
2. MFCC implementation (FFT + mel filterbank + DCT) — small enough to embed
3. Platform glue (capture code above) + permissions + lifecycle

---

## Key Tradeoff

"Always listening while the phone is doing other things" — **doable** with foreground service (Android) and audio background mode (iOS).

"Always-on in the background with no user-visible indicator" — **OS/policy walls**. Especially iOS. Android requires visible notification via foreground service.

This is fine for our use case: Bob knows he's running a voice assistant. Visible notification is expected behavior.

---

## V0 Approach — DECIDED (Bob, 2026-02-13)

**V0: openWakeWord ONNX quick path.** Ship fast, iterate.
- Use openWakeWord pre-trained models via ONNX Runtime Android SDK
- No custom training, no TFLite, no C++ core for V0
- If detection quality insufficient, fall back to push-to-talk while V1 custom model is built

**V1: Custom pipeline using this spec as blueprint.**
- Train custom "Hey Jack" model on Bob's desktop (4070 Ti, 12GB VRAM)
- TFLite int8, C++ shared core for both platforms
- Target: 95%+ accuracy

**Fallback**: Push-to-talk button works without wake word. App is fully functional either way.
