# Jack Product Spec (v1)

## Vision
An earbud-first assistant for learning while working hands-free.

## Core promise
User can ask questions without touching phone, get fast spoken answers, and automatically build a searchable topic-organized learning notebook.

## User stories
- As a worker with occupied hands, I can wake Jack by voice and ask questions.
- As a learner hopping topics, I get notes auto-filed by subject.
- As a returning user, I can quickly find what I learned about a topic.

## In-scope (v1)
1. Wake word + earcon + question capture
2. Spoken answer with low perceived latency
3. Multi-turn follow-up support
4. Auto-summary + full lesson + tags per topic
5. Topic browsing/searching in-app

## Out-of-scope (v1)
- Full Siri replacement
- Broad third-party automation ecosystem
- Multi-device sync with enterprise controls

## Functional requirements
- Wake word works while media apps may be active.
- Assistant supports interruption and follow-up turns.
- Notes include:
  - topic title
  - concise summary bullets
  - full lesson learned
  - tags
  - timestamp/session metadata

## Non-functional requirements
- Keep first audible response low enough to feel conversational.
- Avoid excessive battery drain during listening mode.
- Protect API keys and user content.

## Acceptance criteria
- End-to-end voice loop is reliable in typical work conditions.
- Topic filing quality is good enough that manual correction is rare.
- User can retrieve prior learning by topic in a few seconds.

