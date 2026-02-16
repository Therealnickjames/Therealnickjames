# Jack App Manual QA Script — 2026-02-15

## Scope
Validate the shipped voice-loop reliability, tool-use, fallback, and settings/permissions integrations on physical Android devices.

## Preconditions
- Install latest debug APK.
- Test at least 2 audio routes:
  - phone speaker
  - one headset route (Bluetooth or wired)
- Ensure API keys are configured in app settings.
- For permission-gated tests, grant:
  - microphone
  - notification listener access (for readout test)
  - coarse location (for location context test)

---

## 1) Wake and Turn Lifecycle
1. Start Jack wake service and leave app in normal foreground state.
2. Trigger with wake word.
3. Speak a short request (for example: “What time is it?”).
4. Confirm sequence:
   - wake detected
   - listening starts
   - transcript finalizes
   - response audio plays
   - system returns to wake-ready state
5. Repeat 5 times on speaker route, then 5 times on headset route.

Pass criteria:
- No stuck states.
- No crash/ANR.
- Route transitions do not break next wake cycle.

---

## 2) Media-Button Wake Trigger
1. Connect headset/Bluetooth controls.
2. Trigger secondary wake via:
   - double-tap media button, and
   - long-press media button (if supported by device).
3. Confirm voice session starts without wake-word speech.

Pass criteria:
- At least one supported pattern reliably triggers wake.
- Trigger does not interfere with normal playback controls outside active session.

---

## 3) Conversation Continuity
1. Ask question A (for example: “I’m studying calculus today.”).
2. End turn and wait briefly.
3. Re-wake and ask follow-up B (for example: “Continue from that.”).
4. Confirm follow-up uses prior context.
5. Simulate inactivity beyond TTL (~30 minutes) and re-test follow-up.

Pass criteria:
- Context persists within TTL and expires after TTL.

---

## 4) Claude Tool-Use Roundtrip
Run each utterance and verify expected local action:
- “Set a timer for 2 minutes.”
- “Text Bob that I’ll be late.”
- “What’s the weather right now?”
- “Create a calendar event tomorrow at 10 AM called Standup.”
- “Pause the music.”
- “Share last conversation.”

Pass criteria:
- Tool action executes or opens expected Android intent.
- Assistant returns final spoken response after tool execution.
- No recursive tool loops (bounded rounds).

---

## 5) FAST Local + Offline Fallbacks
### 5A. Offline FAST TTS fallback
1. Disable network.
2. Use FAST-eligible request (time/date/math/weather fallback phrase).
3. Confirm response is still spoken via local TTS fallback when cloud TTS is unavailable.

### 5B. Offline STT fallback
1. Keep network disabled.
2. Force realtime STT startup failure condition.
3. Speak a simple FAST intent and then a complex intent.

Pass criteria:
- FAST intent can still complete with offline transcription path.
- Complex intent returns graceful offline-capability response (no crash/hang).

---

## 6) Barge-In + Earcon
1. Ask for a longer response.
2. While assistant is speaking, interrupt with barge-in phrase (for example: “Jack stop”).
3. Test with earcon toggle ON and OFF.

Pass criteria:
- Playback cancels quickly on valid interruption.
- Earcon is audible only when toggle is ON.

---

## 7) Echo-Cancel Check (Speaker Route)
1. Use speaker route at moderate volume.
2. Run 5 turns where assistant output is long enough to potentially bleed into mic.
3. Observe false triggers / accidental interruption rate.

Pass criteria:
- Reduced self-echo symptoms versus baseline expectation.
- No regression in normal capture quality.

---

## 8) Notification Readout
1. Enable readout setting.
2. Ensure notification-listener access is granted.
3. Connect headset/Bluetooth route.
4. Send test notifications from another app/device.

Pass criteria:
- Incoming notification previews are read aloud on headset/Bluetooth routes.
- Behavior is gated by setting and route.

---

## 9) Location-Aware Context
1. Grant coarse location.
2. Ask location-sensitive query (for example: “What’s nearby?”).
3. Revoke location and repeat.

Pass criteria:
- With permission: context-aware response behavior improves.
- Without permission: graceful fallback (no errors/crash).

---

## 10) Wake Calibration Wizard
1. Open calibration wizard in Settings.
2. Capture 5 wake samples as prompted.
3. Apply suggested threshold.
4. Restart wake service if required.
5. Re-test wake reliability (false accepts vs misses).

Pass criteria:
- Wizard completes without errors.
- Suggested threshold applies successfully.
- Reliability trend improves or remains stable.

---

## 11) Telemetry Panel Sanity
1. Use app for multiple turns including at least one tool call.
2. Open Settings latency debug panel.
3. Verify metric cards populate and display labels/descriptions/badges.
4. Tap reset telemetry counters.

Pass criteria:
- Core turn metrics and tool metrics are visible.
- Reset clears counters and repopulates on new turns.

---

## Defect Logging Template
For each failure, capture:
- Device model + Android version
- Audio route (speaker/wired/Bluetooth)
- Repro steps
- Expected vs actual result
- Timestamp + relevant logcat excerpt
- Severity (`Blocker`, `High`, `Medium`, `Low`)

## Exit Criteria
- No `Blocker` defects.
- All critical paths in Sections 1–6 pass on at least one speaker and one headset route.
- Permission-gated features (Sections 8–9) verified for both granted and denied states.
