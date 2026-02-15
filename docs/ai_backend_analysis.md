# AI Backend API Comparison — Jack Voice Assistant App

**Date:** 2026-02-13  
**Prepared by:** Nexus (Research) via Denny  
**Priority:** HIGH — Unblocks next build phase  
**Status:** Complete

---

## Usage Assumptions

| Parameter | Value |
|-----------|-------|
| Users | 1 (Bob) |
| Interactions/day | 20 |
| Avg audio duration | 15 seconds |
| Audio minutes/month | **150 min** (20 × 15s × 30 days) |
| TTS output chars/month | **~150,000** (~250 chars per response × 600 calls) |
| LLM calls/month | **600** |
| LLM input tokens/month | **~450K** (750 tokens/call avg: system prompt + user + history) |
| LLM output tokens/month | **~90K** (150 tokens/call avg: concise voice responses) |
| Monthly budget target | **~$2.00** |

---

## 1. Speech-to-Text (STT)

### Comparison Matrix

| Provider | Model | Cost/min | Monthly Cost (150 min) | Streaming | Raw PCM16 | Accuracy | Latency | Notes |
|----------|-------|----------|----------------------|-----------|-----------|----------|---------|-------|
| **OpenAI** | gpt-4o-mini-transcribe | $0.003 | **$0.45** | ✅ Yes | ✅ Via API | Very Good | ~1-2s | Newest, cheapest OpenAI option |
| **OpenAI** | gpt-4o-transcribe | $0.006 | $0.90 | ✅ Yes | ✅ Via API | Excellent | ~1-2s | Higher accuracy than mini |
| **OpenAI** | Whisper (legacy) | $0.006 | $0.90 | ❌ Batch only | ✅ Via multipart | Excellent | 2-5s | Proven, widely used |
| **AssemblyAI** | Universal | $0.0025 | **$0.38** | ✅ Yes | ✅ Yes | Excellent | <1s streaming | Cheapest per-minute; requires new API key |
| **Deepgram** | Nova-3 | $0.0077 | $1.16 | ✅ Yes | ✅ Yes (encoding param) | Very Good | <500ms streaming | $200 free credit; fastest streaming latency |
| **Google Cloud** | STT V2 | $0.024 | $2.16* | ✅ Yes | ✅ Yes | Good | 1-3s | *After 60 free min. Requires GCP account. Expensive. |

### PCM16 Support Details
- **OpenAI**: Accepts raw audio via multipart upload (WAV with PCM16 headers). The newer transcribe models accept streaming WebSocket with raw audio.
- **Deepgram**: Native PCM16 support — specify `encoding=linear16` and `sample_rate` in streaming requests. Best raw audio support.
- **AssemblyAI**: Supports PCM16 via streaming WebSocket with encoding specification.
- **Google Cloud**: Supports LINEAR16 encoding natively. Well-documented.

### Privacy Assessment
All four process audio server-side for transcription. None store audio beyond the API call by default when using standard API (not training data):
- **OpenAI**: Zero data retention on API (opt-in to training disabled by default since March 2023).
- **Deepgram**: No data storage by default on API. SOC2 compliant.
- **AssemblyAI**: Audio deleted after processing. SOC2 compliant.
- **Google Cloud**: Data processing only. GCP DPA available.

### 🏆 STT Ranking

| Rank | Provider | Why | Monthly Cost |
|------|----------|-----|-------------|
| **#1** | **OpenAI gpt-4o-mini-transcribe** | Cheapest with existing API key, streaming support, good accuracy. No new account needed. | **$0.45** |
| **#2** | AssemblyAI Universal | Cheapest absolute cost, excellent streaming. But requires new API key/account. | $0.38 |
| **#3** | OpenAI gpt-4o-transcribe | Better accuracy if needed, still uses existing key. | $0.90 |
| **#4** | Deepgram Nova-3 | Best streaming latency, great PCM16 support. Free credits cover months. New account needed. | $1.16 (or free w/ credits) |
| **#5** | Google Cloud STT | Expensive, requires GCP setup. No advantage for this use case. | $2.16 |

**Recommendation:** OpenAI gpt-4o-mini-transcribe. Uses existing API key, $0.45/month, supports streaming. If accuracy proves insufficient, upgrade to gpt-4o-transcribe for $0.90.

---

## 2. Text-to-Speech (TTS)

### Comparison Matrix

| Provider | Model | Cost Basis | Monthly Cost (150K chars) | Voice Quality | Latency | Streaming | Voice Options | Notes |
|----------|-------|-----------|--------------------------|---------------|---------|-----------|---------------|-------|
| **OpenAI** | gpt-4o-mini-tts | ~$0.015/min output | **~$1.50** | Very Good | <1s first byte | ✅ Yes | 11 voices + custom instructions | Newest; token-based pricing; style control via prompt |
| **OpenAI** | tts-1 | $15/1M chars | $2.25 | Good | <1s | ✅ Yes | 6 voices (alloy, echo, fable, onyx, nova, shimmer) | Fast, slightly robotic |
| **OpenAI** | tts-1-hd | $30/1M chars | $4.50 | Very Good | 1-2s | ✅ Yes | Same 6 voices | Better quality, higher latency |
| **Google Cloud** | WaveNet / Neural2 | $16/1M chars | **$0.00** | Good | 1-2s | ❌ No | 400+ voices, 50+ languages | **1M chars/month free tier!** Requires GCP account. |
| **Google Cloud** | Standard | $4/1M chars | **$0.00** | Fair | <1s | ❌ No | 400+ voices | 4M chars/month free tier. Robotic quality. |
| **Google Cloud** | Chirp 3 HD | $30/1M chars | $4.50 | Excellent | 1-3s | ❌ No | Latest, most natural | No free tier. |
| **ElevenLabs** | Multilingual v2 | Plan-based | **$11-26+** | Excellent | <1s | ✅ Yes | Voice cloning, 29+ languages | Best quality. But minimum $5/mo plan; 150K chars needs Creator ($11) + $15 overage. |
| **Play.ht** | PlayHT 2.0 | Plan-based | **$31+** | Very Good | 1-2s | ✅ Yes | Voice cloning, many voices | Creator plan $31/mo. Way over budget. |

### Voice Customization
- **OpenAI gpt-4o-mini-tts**: Text-based style instructions ("speak warmly", "sound excited"). Most flexible for personality tuning without voice cloning.
- **OpenAI tts-1/tts-1-hd**: Fixed voice selection only. No style control.
- **Google Cloud**: SSML support for pitch, rate, volume. Large voice library. No cloning.
- **ElevenLabs**: Voice cloning (instant + professional). Best customization. Most expensive.
- **Play.ht**: Voice cloning available. Good quality but high minimum cost.

### Privacy Assessment
- **OpenAI**: No data retention on API calls.
- **Google Cloud**: Standard GCP data processing. No storage beyond call.
- **ElevenLabs**: Voice cloning data stored on their servers. Privacy concern for cloned voices.
- **Play.ht**: Similar to ElevenLabs — cloned voice data stored.

### 🏆 TTS Ranking

| Rank | Provider | Why | Monthly Cost |
|------|----------|-----|-------------|
| **#1** | **OpenAI gpt-4o-mini-tts** | Best value with existing key. Streaming support. Style control via prompt. Good quality. | **~$1.50** |
| **#2** | Google Cloud WaveNet/Neural2 | **Free** for our volume! But requires GCP account setup, no streaming, adds complexity. | **$0.00** |
| **#3** | OpenAI tts-1 | Simpler, proven, existing key. Slightly worse than gpt-4o-mini-tts. | $2.25 |
| **#4** | OpenAI tts-1-hd | Better quality if budget allows. | $4.50 |
| **#5** | ElevenLabs | Best quality but 5-13x over budget. Phase 2 consideration. | $11-26 |
| **#6** | Play.ht | Over budget. No advantage over ElevenLabs. | $31+ |

**Recommendation:** OpenAI gpt-4o-mini-tts. Uses existing API key, ~$1.50/month, supports streaming for responsive UX, and text-based style instructions let us give "Jack" a personality without voice cloning. If we want to save more, Google Cloud WaveNet is free but requires a new account and doesn't support streaming.

---

## 3. Large Language Model (LLM)

### Comparison Matrix

| Provider | Model | Input $/MTok | Output $/MTok | Monthly Cost | Quality | Latency (TTFT) | Function Calling | Notes |
|----------|-------|-------------|--------------|-------------|---------|----------------|-----------------|-------|
| **OpenAI** | GPT-4o-mini | $0.15 | $0.60 | **$0.12** | Good | <500ms | ✅ Excellent | Cheapest capable model. Great for conversational use. |
| **Anthropic** | Claude Haiku 3.5 | $0.80 | $4.00 | **$0.72** | Good+ | <500ms | ✅ Good | Better instruction following. Existing key. |
| **Anthropic** | Claude Haiku 4.5 | $1.00 | $5.00 | **$0.90** | Very Good | <500ms | ✅ Good | Latest Haiku. Slightly better quality. |
| **OpenAI** | GPT-4o | $2.50 | $10.00 | **$1.95** | Excellent | 500ms-1s | ✅ Excellent | Premium quality. Near budget limit alone. |
| **Anthropic** | Claude Sonnet 4.5 | $3.00 | $15.00 | **$2.70** | Excellent | 500ms-1s | ✅ Excellent | Best reasoning. Over budget alone. |

### Conversational Quality Assessment
For a **voice assistant** (short, natural responses):
- **GPT-4o-mini**: Good at conversational tone. Occasionally shallow on complex questions. Excellent function calling for tool use (timers, reminders, etc.).
- **Claude Haiku 3.5/4.5**: Slightly more natural conversational style. Better at following complex system prompts for personality. Function calling solid but marginally behind OpenAI's implementation.
- **GPT-4o**: Premium quality. Noticeably better reasoning. Overkill for most voice assistant queries.
- **Claude Sonnet 4.5**: Best overall quality and reasoning. 200K context window. Expensive for routine use.

### Function Calling Support
- **OpenAI (all models)**: Native tool/function calling. Well-documented. JSON mode. Parallel function calls supported.
- **Anthropic (all models)**: Tool use supported. Slightly different API shape. Works well but OpenAI has more mature ecosystem.

### Privacy Assessment
- **OpenAI**: API data not used for training (default since March 2023). Zero data retention option available.
- **Anthropic**: API data not used for training. 30-day safety retention, then deleted. Can request zero retention.

### 🏆 LLM Ranking

| Rank | Provider | Why | Monthly Cost |
|------|----------|-----|-------------|
| **#1** | **GPT-4o-mini** | Incredibly cheap ($0.12/mo). Good quality for voice assistant. Best function calling. Existing key. | **$0.12** |
| **#2** | Claude Haiku 3.5 | Better conversational feel. Existing key. 6x more expensive but still cheap. | $0.72 |
| **#3** | Claude Haiku 4.5 | Latest Haiku, marginal quality bump over 3.5. | $0.90 |
| **#4** | GPT-4o | Premium quality. Use for fallback on complex queries. | $1.95 |
| **#5** | Claude Sonnet 4.5 | Best quality but over budget as sole LLM. | $2.70 |

**Recommendation:** GPT-4o-mini as primary LLM at $0.12/month. Consider a **hybrid approach**: GPT-4o-mini for routine queries, escalate to Claude Haiku 3.5 or GPT-4o for complex ones (adds negligible cost at low escalation rate).

---

## 4. Combined Stack Recommendations

### Option A: All-OpenAI Stack (RECOMMENDED)
Uses only existing OpenAI API key. Simplest integration.

| Capability | Service | Monthly Cost |
|-----------|---------|-------------|
| STT | OpenAI gpt-4o-mini-transcribe | $0.45 |
| TTS | OpenAI gpt-4o-mini-tts | $1.50 |
| LLM | OpenAI GPT-4o-mini | $0.12 |
| **Total** | | **$2.07** |

✅ Single API key  
✅ Single vendor  
✅ All streaming-capable  
✅ Within ~$2 budget  
✅ No new accounts needed  
⚠️ Slightly over $2 target (by $0.07)

### Option B: OpenAI + Google Cloud TTS (Budget Optimized)
Adds Google Cloud for free TTS tier.

| Capability | Service | Monthly Cost |
|-----------|---------|-------------|
| STT | OpenAI gpt-4o-mini-transcribe | $0.45 |
| TTS | Google Cloud WaveNet | $0.00 |
| LLM | GPT-4o-mini | $0.12 |
| **Total** | | **$0.57** |

✅ Well under budget  
✅ Room for LLM upgrades  
⚠️ Requires GCP account setup  
⚠️ Google TTS doesn't support streaming (higher perceived latency)  
⚠️ Two vendor integrations

### Option C: OpenAI STT/TTS + Claude LLM (Best Quality)
Leverages both existing API keys.

| Capability | Service | Monthly Cost |
|-----------|---------|-------------|
| STT | OpenAI gpt-4o-mini-transcribe | $0.45 |
| TTS | OpenAI gpt-4o-mini-tts | $1.50 |
| LLM | Claude Haiku 3.5 | $0.72 |
| **Total** | | **$2.67** |

✅ Best conversational quality  
✅ Uses both existing keys  
⚠️ Over $2 budget by $0.67  
⚠️ Two vendor API integrations in app

### Option D: Hybrid LLM (Best of Both)
GPT-4o-mini default, Claude Haiku for complex queries.

| Capability | Service | Monthly Cost |
|-----------|---------|-------------|
| STT | OpenAI gpt-4o-mini-transcribe | $0.45 |
| TTS | OpenAI gpt-4o-mini-tts | $1.50 |
| LLM (primary) | GPT-4o-mini (~90% of calls) | $0.11 |
| LLM (complex) | Claude Haiku 3.5 (~10% of calls) | $0.07 |
| **Total** | | **$2.13** |

✅ Best quality/cost ratio  
✅ Uses both existing keys  
⚠️ More complex routing logic in app  
⚠️ Slightly over $2

---

## 5. Final Recommendation

### **Go with Option A: All-OpenAI Stack**

**Rationale:**
1. **Simplicity** — Single API key, single SDK, single billing. Critical for Phase 1 with no backend server (app talks directly to APIs).
2. **Budget** — $2.07/month, essentially at target. The $0.07 overage is negligible.
3. **Streaming** — All three services support streaming, enabling low-latency voice interaction (speak → transcribe in real-time → LLM streams response → TTS streams audio back).
4. **PCM16** — OpenAI transcribe models accept raw audio formats.
5. **Privacy** — OpenAI API has zero data retention by default. No audio/text stored beyond the API call.
6. **Existing keys** — No new accounts, no GCP setup, no additional API keys to manage.
7. **Upgrade path** — Can swap GPT-4o-mini for Claude Haiku or GPT-4o later with minimal code changes (just endpoint + model parameter).

### Migration Path (Phase 2+)
- If voice quality becomes critical: evaluate ElevenLabs ($11+/mo) or OpenAI tts-1-hd ($4.50)
- If LLM quality needs improvement: swap to Claude Haiku 4.5 ($0.90) or GPT-4o ($1.95)
- If STT accuracy insufficient: upgrade to gpt-4o-transcribe ($0.90) or add Deepgram ($200 free credit)
- If budget allows: implement hybrid LLM routing (Option D)

---

## Appendix: Data Sources & Methodology

- Pricing data gathered 2026-02-13 from official pricing pages and third-party aggregators
- OpenAI pricing: platform.openai.com/docs/pricing (verified Feb 2026)
- Anthropic pricing: platform.claude.com (Claude 4.5 series, late 2025 release)
- Google Cloud: cloud.google.com/text-to-speech/pricing, cloud.google.com/speech-to-text/pricing
- Deepgram: deepgram.com/pricing, brasstranscripts.com analysis
- AssemblyAI: assemblyai.com/pricing, brasstranscripts.com analysis
- ElevenLabs: elevenlabs.io/pricing/api, flexprice.io breakdown
- Monthly cost calculations use the usage assumptions at top of document
- All prices are pay-as-you-go rates unless noted otherwise
