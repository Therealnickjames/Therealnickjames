# Jack App Release Notes — 2026-02-15

## Summary
This release hardens Jack’s end-to-end voice loop for hands-free reliability and lower perceived latency, while adding practical assistant actions and resilient offline fallbacks.

## Highlights
- Conversation continuity across wake cycles (recent context restore with inactivity expiry).
- Claude native tool-use roundtrip (`tool_use` → local execution → `tool_result` → final spoken response).
- Headset media-button wake trigger (double-tap / long-press) as secondary activation path.
- Barge-in acknowledgement earcon for clearer interruption UX.
- Assistant personalization controls (voice + personality) and proactive local-context prompt injection.
- Offline resilience: FAST local TTS fallback and offline STT fallback path.
- Recorder echo-cancel upgrade via `AcousticEchoCanceler` when available.
- Conversation sharing by voice command (tool + local FAST fallback).
- Wake calibration wizard with suggested threshold and analytics-oriented guidance.
- Notification readout option for headset/Bluetooth routes.
- Location-aware context injection (coarse location, permission-gated).

## Tooling and Reliability
- Added bounded tool loop guardrail: max 2 tool rounds per turn.
- Added tool telemetry metrics:
  - `tool_execution_ms`
  - `tool_followup_claude_ms`
  - `tool_roundtrip_ms`
  - `tool_call_count`
  - `tool_rounds_per_turn`
- Added warm continuation support with telemetry metric `claude_warmup_ms`.

## User-Visible Settings Additions
- Barge-in earcon toggle.
- Personality preset and TTS voice selector.
- Proactive context injection toggle.
- Offline FAST TTS fallback toggle.
- Offline STT fallback toggle.
- Notification readout toggle.
- Wake calibration wizard controls and guidance.
- Latency debug panel improvements (labels, descriptions, metric-type badges, ordering).

## Operational Notes
- Notification readout requires Android notification-listener access to be granted by the user.
- Location-aware context requires coarse location permission.
- Full compile validation is currently blocked in this environment: `JAVA_HOME` is not configured.

## Recommended Verification Scope
- Hands-free wake/listen/speak loop across speaker, wired, and Bluetooth routes.
- Barge-in interruption consistency while assistant is speaking.
- Tool-path actions: timer, SMS draft, weather, calendar, media control, share-last-conversation.
- Offline behavior with network disabled (FAST local responses, offline TTS/STT fallbacks).
- Wake calibration flow quality before/after applying suggested threshold.
- Telemetry reset and metric population in Settings latency panel.
