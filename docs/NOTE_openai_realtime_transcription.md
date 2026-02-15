# OpenAI Realtime Transcription (WebSocket) — protocol notes (Week 1)

## Executive decision (2026-02-15)
We are using **OpenAI Realtime API directly** (no proxy) with **24kHz mono PCM16**.

### Endpoint
`wss://api.openai.com/v1/realtime?model=gpt-4o-mini-transcribe`

### Auth headers
- `Authorization: Bearer <OPENAI_API_KEY>`
- `OpenAI-Beta: realtime=v1`

## Audio format
- Sample rate: **24,000 Hz**
- Channels: **mono (1)**
- Format: **PCM16 signed little-endian**

Android mic capture is typically **16kHz**, so we resample **16k → 24k** on-device (linear interpolation is fine for Week 1).

## WebSocket protocol (JSON events)
### Send audio
```json
{"type":"input_audio_buffer.append","audio":"<base64 pcm16 24k>"}
```

### Receive partial transcript
```json
{"type":"response.audio_transcript.delta","delta":"..."}
```

### Receive final transcript
```json
{"type":"conversation.item.input_audio_transcription.completed","transcript":"..."}
```

## Android implementation notes
- Resampling must run off the main thread (do it in the audio pipeline / background dispatcher).
- Base64 must be `NO_WRAP`.
- ConnectionManager exposes SharedFlows for partial + final transcript events.
