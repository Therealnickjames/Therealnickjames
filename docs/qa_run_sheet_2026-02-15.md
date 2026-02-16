# Jack App QA Run Sheet (One-Page) — 2026-02-15

Use this sheet during device validation. Check each item and capture failures inline.

## Run Metadata
- Date/Time:
- Tester:
- Build:
- Device + Android:
- Route: ☐ Speaker ☐ Wired ☐ Bluetooth
- Network: ☐ Online ☐ Offline

## Critical Path Checklist
- ☐ Wake → Listen → Respond → Return-to-wake loop passes (5/5)
- ☐ Media-button wake trigger works (double-tap/long-press supported path)
- ☐ Barge-in interrupts playback reliably
- ☐ Earcon behavior correct (ON = audible, OFF = silent)
- ☐ Conversation continuity works within TTL
- ☐ Continuity expires after inactivity TTL

## Tool-Use Checklist
- ☐ Set timer command works
- ☐ SMS draft command opens expected intent
- ☐ Weather command returns valid response
- ☐ Calendar event command opens insert flow
- ☐ Media control command executes expected action
- ☐ Share last conversation command opens share sheet

## Offline/Fallback Checklist
- ☐ FAST local response still spoken with network OFF
- ☐ Offline STT fallback handles simple FAST intent
- ☐ Complex offline request gives graceful capability response

## Permission-Gated Features
- ☐ Notification readout: enabled + access granted + headset route works
- ☐ Notification readout disabled state behaves correctly
- ☐ Location-aware response improves with coarse location granted
- ☐ Location denied state degrades gracefully

## Calibration + Telemetry
- ☐ Wake calibration wizard completes 5 samples
- ☐ Suggested threshold applies successfully
- ☐ Latency panel shows core + tool metrics
- ☐ Telemetry reset clears and repopulates counters

## Result Summary
- Blockers: ____
- High: ____
- Medium: ____
- Low: ____
- Overall: ☐ PASS ☐ FAIL

## Failure Log (repeat as needed)
- Case:
- Steps:
- Expected:
- Actual:
- Severity: ☐ Blocker ☐ High ☐ Medium ☐ Low
- Timestamp + logcat marker:
