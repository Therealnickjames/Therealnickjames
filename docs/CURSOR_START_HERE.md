# Cursor Starter Pack for Jack

This file is the fastest way to onboard Cursor (and future coding agents) to this repo.

## Product in one line
Jack is an Android, voice-first learning assistant: wake word -> earbud conversation -> auto-summarized notes filed by topic.

## Primary user flow (North Star)
1. User is working, possibly listening to Spotify.
2. User says: **"Hey Jack"**.
3. Earcon confirms wake.
4. User asks a question hands-free.
5. Assistant responds in audio quickly.
6. Conversation is summarized and filed by topic (short + full lesson).
7. Follow-ups continue as one conversation until topic drift/timeout.

## Current module map
- `app/`: Android app shell, UI screens, wakeword service wiring
- `feature/voice/`: End-to-end voice orchestration and runtime behavior
- `core/network/`: OpenAI realtime STT, Claude streaming, OpenAI TTS
- `core/audio/`: recording, playback, VAD, resampling
- `core/database/`: Room entities/DAO for notes/settings
- `docs/`: architecture and QA notes

## What to optimize first
1. Wake word reliability in noise/music
2. End-to-end latency (first audio response)
3. Correct topic filing and retrieval
4. Multi-turn follow-up quality

## Definition of "great"
- Wake word works reliably around media playback.
- First spoken response starts quickly and feels conversational.
- Notes are correctly grouped by subject with minimal cleanup.
- User can retrieve learning quickly by topic/time.

## Suggested first tasks for Cursor
- Add latency budget dashboard/log events for each stage.
- Add topic drift splitter for conversation-to-note grouping.
- Harden wake-word eval harness (false accept/reject across noise profiles).
- Add explicit Spotify duck/pause/resume behavior contract.

