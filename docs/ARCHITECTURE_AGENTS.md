# Architecture Agents for Jack

Use these as role-based "agents" (human or AI) to parallelize design and implementation.

## 1) Wake Word Agent
**Goal:** Reliable "Hey Jack" detection without Porcupine.

### Owns
- `app/src/main/java/com/jackassistant/app/wakeword/`
- model artifacts in `app/src/main/assets/models/`
- training/eval docs in `docs/`

### Inputs
- Positive/negative wake datasets
- environment/noise profiles
- false accept/reject telemetry

### Outputs
- quantized model artifact
- threshold/smoothing defaults
- eval report by scenario

### KPIs
- false accept rate while media playback is active
- false reject rate in realistic work environments
- CPU/battery impact

---

## 2) Realtime Voice Pipeline Agent
**Goal:** Minimize time from end-of-user-speech to first assistant audio.

### Owns
- `feature/voice/src/main/java/com/jackassistant/app/voice/VoiceLoopOrchestrator.kt`
- `core/network/src/main/java/com/jackassistant/app/network/`
- `core/audio/src/main/java/com/jackassistant/app/audio/`

### Responsibilities
- tune endpointing and barge-in
- reduce STT/TTS pipeline handoff costs
- keep playback continuous and cancellable

### KPIs
- p50/p95 `turn_claude_first_delta_ms`
- p50/p95 `turn_tts_first_byte_ms`
- p50/p95 `turn_first_playback_ms`
- total turn time

---

## 3) Conversation + Notes Intelligence Agent
**Goal:** Turn voice sessions into useful, correctly grouped learning notes.

### Owns
- note classification/summary logic
- topic grouping/splitting heuristics
- markdown + Room persistence strategy

### Responsibilities
- generate concise topic titles
- produce short summary + full lesson per topic
- handle topic hopping and follow-up continuity

### KPIs
- % notes correctly filed by subject
- manual edit rate by user
- retrieval success for "what did I learn about X"

---

## 4) Earbud UX Agent
**Goal:** Make interaction feel hands-free and trustworthy.

### Owns
- earcon behavior
- media duck/pause/resume rules
- interruptibility and follow-up windows

### Responsibilities
- define state transitions for listening/thinking/speaking
- keep audible cues short and unambiguous
- preserve user control (cancel/retry)

### KPIs
- wake acknowledgement speed
- accidental interruption rate
- subjective smoothness ratings

---

## 5) Platform/Security Agent
**Goal:** Keep keys/data safe while preserving low-friction usage.

### Owns
- keystore integration
- local note storage policy
- optional sync/export hardening

### KPIs
- auth/key failure rate
- no secret leakage in logs
- reliable recovery after app/process restart

---

## Working Agreement Between Agents
1. Any latency-impacting change must emit telemetry.
2. Any wake-word change must include eval matrix results.
3. Any notes schema change must include migration strategy.
4. Keep user-facing behavior documented in `docs/PRODUCT_SPEC.md`.

