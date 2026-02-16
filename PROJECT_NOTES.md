# PROJECT_NOTES.md — Jack App

> Agent working reference. Read this before starting any task on this project.
> Update after completing each task. This is YOUR memory for this project.

## Overview
Voice-first AI learning assistant for Android. Wake word "Hey Jack." User talks, AI responds, conversations become searchable notes with smart auto-categorization. Phase 1 = personal use for Bob (one user, his API keys).

## My Role
All Android/Kotlin implementation. I own every `.kt` file in this project. I receive specs from Mobile Lead (Compass), implement, verify build, deliver APK.

## Tech Stack
- **Language:** Kotlin 1.8+
- **UI:** Jetpack Compose, Material Design 3
- **Architecture:** MVVM, ViewModel, Repository pattern
- **Audio:** AudioRecord (16kHz mono PCM), ExoPlayer for playback
- **Wake Word:** ONNX Runtime (`com.microsoft.onnxruntime:onnxruntime-android:1.16.3`), openWakeWord models
- **Database:** Room (SQLite) for notes/conversations
- **Networking:** OkHttp for API calls (Anthropic Claude, OpenAI STT/TTS)
- **Security:** Android Keystore for API key encryption, EncryptedSharedPreferences
- **Min SDK:** API 26 (Android 8.0), Target SDK: 34
- **Build:** Gradle with R8 minification

## File Map
```
app/src/main/java/com/jackassistant/app/
├── audio/
│   ├── AudioConstants.kt          ← Sample rates, silence thresholds
│   ├── AudioFocusController.kt    ← Audio focus management
│   ├── AudioPlaybackManager.kt    ← ExoPlayer wrapper, TTS playback
│   ├── AudioRecordingManager.kt   ← AudioRecord capture, VAD
│   ├── EnergyVad.kt               ← Voice activity detection (energy-based)
│   ├── OnnxWakeWordEngine.kt      ← ONNX inference pipeline (3-model)
│   ├── Pcm16AudioRecorder.kt      ← Low-level PCM recorder
│   └── WakeWordService.kt         ← Foreground service, wake word detection
├── data/
│   ├── NoteDao.kt                 ← Room DAO, search/filter queries
│   ├── NoteDatabase.kt            ← Room database
│   └── NoteEntity.kt              ← Note data model
├── network/
│   ├── AnthropicApiService.kt     ← Claude Sonnet API (LLM brain)
│   ├── OpenAiSttService.kt        ← Whisper transcription
│   └── OpenAiTtsService.kt        ← TTS with Echo voice
├── security/
│   └── KeystoreManager.kt         ← API key encryption/storage
├── ui/
│   ├── HomeScreen.kt              ← Main voice interaction screen
│   ├── HistoryScreen.kt           ← Conversation history
│   ├── NotesScreen.kt             ← Saved notes browser
│   └── SettingsScreen.kt          ← API keys, thresholds, biometric toggle
├── viewmodel/
│   ├── HomeViewModel.kt           ← Voice loop orchestration
│   ├── VoiceViewModel.kt          ← Voice state management
│   ├── NotesViewModel.kt          ← Notes list/search
│   └── HistoryViewModel.kt        ← Conversation history
├── NoteClassifier.kt              ← Smart auto-categorization (Claude JSON)
├── VoiceInteractionManager.kt     ← Orchestrates STT→LLM→TTS pipeline
└── MainActivity.kt                ← Entry point, navigation
app/src/main/assets/models/
├── melspectrogram.onnx             ← openWakeWord preprocessing (1.3MB)
├── embedding_model.onnx            ← openWakeWord embeddings (1.3MB)
├── hey_jack.onnx                   ← STAND-IN (actually hey_jarvis v0.1, 1.2MB)
└── README.md                       ← Documents model status
```

## Architecture Decisions
- **No custom backend server** — App talks directly to APIs (Anthropic, OpenAI). Phase 1 simplicity.
- **Conversation-level saving, not per-turn** — One note per conversation session. Claude generates structured summary.
- **Smart auto-categorization** — Claude returns topic + tags in JSON alongside response. No user-created folders.
- **Biometric auth defaults OFF** — V0 personal use doesn't need it. Caused key persistence bug when ON.
- **ONNX for wake word** — 3-model pipeline (melspectrogram → embedding → classifier). Stand-in model responds to "Hey Jarvis" not "Hey Jack" — real model needs training.
- **R8 minification ON** — Reduces APK from 64MB to ~46MB.
- **AudioRecord over MediaRecorder** — Need raw PCM for wake word ONNX inference.

## Current State
- **Build:** PASSING (`./gradlew assembleDebug` — ~16s last run)
- **APK:** `app/build/outputs/apk/debug/app-debug.apk`
- **Phase:** Phase 1 stabilization — wake word foreground service compliance fixed
- **Last commit:** `4596aad` (WakeWordService manifest/service-type/background-start fixes)
- **Open issues:** Remaining issues are non-P0 (critical/high list triage ongoing)

## Gotchas
- **KeystoreManager biometric bug** — `setUserAuthenticationRequired(true)` causes silent key failures if biometric not configured. Fixed: defaults to `false`.
- **AudioRecord callback thread** — Writes to ByteArrayOutputStream from AudioRecord's internal thread. NOT thread-safe. CRITICAL fix needed (use Channel or Mutex).
- **MP3 cache never cleaned** — `AudioPlaybackManager.playMp3Bytes()` writes to cache/tts/ but never deletes. Unbounded growth.
- **State race in AudioPlaybackManager** — `onIsPlayingChanged(false)` can overwrite `Completed` with `Paused`.
- **EnergyVad bounds** — No validation on `length` parameter. Negative values corrupt timing.
- **Network logging** — Must not expose API keys or user content. Fixed: BASIC in debug with Authorization/x-api-key redacted; NONE in release.
- **"Hey Jack" model is fake** — `hey_jack.onnx` is actually `hey_jarvis_v0.1.onnx` renamed. Needs real training.
- **ExoPlayer UI module** — Dead weight for audio-only. R8 strips it but adds build noise.

## Anti-Echo Barge-In Tuning (2026-02-15)
- **Location:** `app/src/main/java/com/jackassistant/app/audio/AudioConstants.kt`
- **Routing behavior:** Profiles auto-select by output route at runtime:
	- `Speaker` / `Earpiece` → stricter profile
	- `Bluetooth` / `Wired` → faster, more permissive profile
	- `Unknown` → balanced default profile
- **Controls:**
	- `BARGE_IN_PROFILE_DEFAULT`
	- `BARGE_IN_PROFILE_SPEAKER`
	- `BARGE_IN_PROFILE_HEADSET`
	- `BARGE_IN_RECENT_AUDIO_BUFFER_MS`
- **Current profile values:**
	- `DEFAULT`: chars `8`, words `2`, window `1200ms`, VAD frames `6`, peak `-42f`
	- `SPEAKER`: chars `8`, words `3`, window `1400ms`, VAD frames `9`, peak `-36f`
	- `HEADSET`: chars `6`, words `2`, window `900ms`, VAD frames `4`, peak `-46f`
- **Quick calibration loop:**
	1. Start from defaults.
	2. Play a long assistant response and stay silent; if interruption happens, tighten thresholds (increase words/VAD/dBFS).
	3. During playback, say "Jack stop" naturally; if no interruption, relax thresholds (decrease words/VAD/dBFS).
	4. Repeat per route (speaker, wired, Bluetooth) and pick the most conservative setting that still interrupts reliably.
- **Debug logs (barge-in decisions):**
	- `adb logcat | grep -E "VoiceLoopOrchestrator|barge_in_(accept|reject)"`

## Latency Telemetry (2026-02-15)
- **Source:** `VoiceLoopOrchestrator` emits one structured line per completed turn:
	- `latency_turn transcriptChars=<n> claudeFirstDeltaMs=<ms> ttsFirstByteMs=<ms> firstPlaybackMs=<ms> totalTurnMs=<ms>`
- **Rolling percentiles:** `LatencyTelemetry` keeps a rolling window and logs summary every 10 samples:
	- `metric=<name> n=<window_count> total=<total_count> min=<ms> p50=<ms> p90=<ms> p95=<ms> max=<ms>`
	- Metrics now recorded: `wake_to_listening_ms`, `turn_claude_first_delta_ms`, `turn_tts_first_byte_ms`, `turn_first_playback_ms`, `turn_total_ms`
	- Endpointing mode counters: `endpointing_mode_count_default`, `endpointing_mode_count_high_confidence`, `endpointing_mode_count_fast`
	- Settings now includes one-tap reset: **Latency debug → Reset telemetry counters**
- **Definitions:**
	- `claudeFirstDeltaMs`: STT final transcript received → first Claude streaming delta
	- `ttsFirstByteMs`: STT final transcript received → first byte from OpenAI TTS stream
	- `firstPlaybackMs`: STT final transcript received → ExoPlayer first PLAYING state for this turn
	- `totalTurnMs`: STT final transcript received → turn completion (after playback ends)
- **Log filter:**
	- `adb logcat | grep -E "VoiceLoopOrchestrator|LatencyTelemetry|latency_turn|barge_in_(accept|reject)"`

## Adaptive Endpointing (2026-02-15)
- **Goal:** reduce perceived turn latency by shortening server VAD silence timeout when intent confidence is high.
- **Runtime behavior:** `VoiceLoopOrchestrator` adjusts OpenAI transcription `turn_detection.silence_duration_ms` via `session.update` during partial/final routing.
- **Profiles:**
	- FAST + high confidence → shorter silence (`routing_endpointing_fast_silence_ms`)
	- High confidence non-FAST → medium silence (`routing_endpointing_high_confidence_silence_ms`)
	- Uncertain/default → longer silence (`routing_endpointing_default_silence_ms`)
- **Settings:**
	- `routing_adaptive_endpointing_enabled`
	- `routing_endpointing_high_confidence_min`
	- `routing_endpointing_fast_silence_ms`
	- `routing_endpointing_high_confidence_silence_ms`
	- `routing_endpointing_default_silence_ms`
- **Debug log marker:**
	- `endpointing_update silenceMs=<ms>`
	- `endpointing_mode mode=<default|high_confidence|fast>`

## Speculative FAST TTS (2026-02-15)
- **Goal:** reduce perceived latency by pre-synthesizing likely FAST local responses during partial transcript streaming.
- **Behavior:** when partial routing is FAST at high confidence and partial length is sufficient, orchestrator starts TTS stream early and reuses it if final intent/response match.
- **Safety:** speculation is canceled on mismatch, FULL fallback, barge-in, and stop.
- **Settings UI:** configurable in `SettingsScreen` under routing tuning (enable toggle + confidence + min partial chars), including reset-to-default wiring.
- **Settings keys:**
	- `routing_fast_speculative_enabled`
	- `routing_fast_speculative_min_confidence`
	- `routing_fast_speculative_min_partial_chars`
- **Debug markers:**
	- `fast_speculation_start ...`
	- `fast_speculation_reuse ...`
	- `fast_speculation_clear reason=...`

## Wake-Word Reliability Hardening (2026-02-15)
- **Double-check trigger gate:** wake trigger now requires consecutive hot frames (route-profile controlled) instead of a single smoothed-threshold crossing.
- **Noisy-environment thresholding:** detection threshold is temporarily increased in louder conditions (based on per-chunk RMS dB) to reduce false accepts.
- **Implementation:** `WakeWordService` now combines smoothed probability + minimum raw probability check before trigger.
- **Route-aware profiles:** wake trigger logic now applies stricter profile on speaker route (higher threshold delta, more consecutive frames, longer refractory) and more permissive profile for Bluetooth/wired headsets.
- **Debug marker:** `wakeword_route type=<Bluetooth|Wired|Speaker|Unknown>`
	- `telemetry_reset all_metrics_cleared=true`

## Wake Calibration Presets (2026-02-15)
- **Module:** `app/src/main/java/com/jackassistant/app/wakeword/WakeWordCalibration.kt`
- **Profiles:** `R1`, `R2`, `R3`, and `CUSTOM` persisted in SharedPreferences.
- **Runtime wiring:** `WakeWordService` now reloads calibration on start and applies:
	- wake threshold (`wake_word_detection_threshold`)
	- smoothing frames (`wake_word_smoothing_frames`)
	- base refractory ms (`wake_word_refractory_ms`)
- **Settings UI:** Voice settings now expose one-tap preset apply + manual sliders for smoothing and refractory (manual edits switch profile to `CUSTOM`).
- **Debug marker:** `wakeword_calibration profile=<...> threshold=<...> smoothing=<...> refractoryMs=<...>`

## Orchestration Status (2026-02-15)
- **Wake word handoff:** Home now auto-starts voice loop from both launch intent extras (`speech_detected` / `wake_word_detected`) and runtime `com.jackassistant.WAKE_WORD_DETECTED` broadcast.
- **Partial-time intent routing:** `RuleBasedIntentRouter` runs during streaming partial transcripts; can request prewarm and decide FAST vs FULL before final transcript.
- **FAST local path:** `LocalFastPathResponder` handles time/date/math/weather fallback locally and bypasses Claude when router returns `FAST` and confidence meets the runtime threshold (`routing_fast_path_min_confidence`); otherwise auto-fallbacks to FULL.
- **FULL cloud path:** Claude SSE remains default for complex/undecided requests; sentence chunker + streaming Opus TTS overlap unchanged.

## Smart Markdown Filing (2026-02-15)
- **Store class:** `app/src/main/java/com/jackassistant/app/data/repository/MarkdownNoteStore.kt`
- **Write path:** auto-saves each completed turn as Markdown with YAML frontmatter.
- **File layout:** `filesDir/smart_notes/<topic>/<yyyy>/<MM>/<timestamp>_<slug>.md`
- **Metadata:** `id`, `timestamp_ms`, `date`, `topic`, `type`, `tags`
- **Body sections:** `## User` and `## Jack`
- **Search index:** `filesDir/smart_notes/index.json` for fast filtering by time/date/topic/query.
- **Fallback behavior:** Room save remains enabled; markdown writes run best-effort in parallel.

## Voice Note Readback (2026-02-15)
- **Intent:** FAST local route `note_readback` (no Claude needed) for commands like:
	- "Read me back the notes from this morning"
	- "Review my notes from yesterday"
	- "Read my notes from this week"
- **Navigation intent:** FAST local route `note_readback_nav` for continuation commands:
	- "Next note"
	- "Read next one"
	- "Skip"
	- "Repeat last" / "Say that again"
	- "Start over" / "From the top"
- **Data source:** Markdown index (`smart_notes/index.json`) via `MarkdownNoteStore.search(...)`.
- **Response:** short spoken summary with note count + top note previews.
- **Router controls:**
	- `routing_fast_note_readback_enabled`
	- `routing_fast_note_readback_confidence`

## Routing Settings Surface (2026-02-15)
- **Storage:** SharedPreferences `jack_user_settings`
- **Config module:** `app/src/main/java/com/jackassistant/app/routing/RoutingSettings.kt`
- **Runtime consumers:**
	- `RuleBasedIntentRouter` (FAST enable flags, per-intent confidence, default/complex confidence, prewarm policy)
	- `VoiceLoopOrchestrator` (FAST minimum confidence gate)
- **UI controls:** `SettingsScreen` now exposes all routing knobs:
	- FAST enable toggles: time/date/math/weather
	- FAST confidence per intent
	- FAST minimum confidence gate
	- Complex partial/final confidence
	- Default partial/final confidence
	- Prewarm-on-undecided and prewarm-on-complex toggles

## Task History
- **2026-02-13** — Wave 1: Voice loop (AudioPlaybackManager, STT, LLM, TTS, VoiceInteractionManager). BUILD SUCCESSFUL.
- **2026-02-13** — Wave 2: Wake word, NoteClassifier, NoteDao search, auto-save. BUILD SUCCESSFUL. (First attempt had phantom code — re-dispatched with verify-on-disk.)
- **2026-02-14** — Wave 3: UI wired to real backend. 34 Kotlin files total. BUILD SUCCESSFUL. Committed `e040633`.
- **2026-02-14** — Keystore bug fix: biometric defaults OFF, error states in HomeScreen, Settings toggle. BUILD SUCCESSFUL.
- **2026-02-14** — ONNX wake word engine + noise threshold slider. BUILD SUCCESSFUL.
- **2026-02-14** — Phase 1 stabilization dispatched: P0 critical/high fixes from batch code review. IN PROGRESS.
- **2026-02-15** — P0 network layer: disable BODY logging + redact auth headers, safeApiCall retries fixed, try/catch on callers, STT multipart fixed. BUILD SUCCESSFUL. Committed `7708718`.
- **2026-02-15** — P0 wake word foreground service: manifest service declaration + required permissions, API 34 startForeground(serviceType), replace background startActivity with full-screen intent notification + broadcast. BUILD SUCCESSFUL. Committed `4596aad`.
- **2026-02-15** — Latency pass: anti-echo barge-in + route-aware thresholds + decision logging, STT send-path optimized (no per-frame coroutine), bounded mic chunk queue to prefer fresh audio, sentence chunker made more eager, smaller TTS stream copy chunks for earlier playback start.
- **2026-02-15** — Orchestration pass: wake-word auto-start wired in HomeScreen (intent + broadcast), partial-time rule-based `IntentRouter` integrated, local FAST-path responder added for time/date/math/weather-fallback, FULL path retained for complex requests.
- **2026-02-15** — Routing hardening: FAST confidence gate added in orchestrator (runtime threshold from settings; low-confidence FAST falls back to FULL).
- **2026-02-15** — Settings expansion: added high-granularity routing controls (toggles + confidence sliders + prewarm policies) backed by `RoutingSettings` and wired live into router/orchestrator.
- **2026-02-15** — Stability fixes: eliminated duplicate STT delta/final emission in `ConnectionManager` fallback parsing path, made Claude SSE retries rebuild request/body each attempt, replaced hard 60s streaming session cutoff with inactivity-aware stop logic, and gated wake-word detector restart until `JackStreamingService` interaction is inactive to reduce mic contention.
- **2026-02-15** — Reliability follow-up: voice turns now refresh cached API keys each turn (handles in-session key rotation), TTS chunk stream failures are isolated via supervisor scope (prevents whole-turn cancellation on late chunk errors), and `AudioPlaybackManager` now sweeps `cacheDir/tts` by age and file count to prevent unbounded cache growth.
