package com.jackassistant.app.audio

/**
 * Audio format constants for streaming transcription to OpenAI Realtime.
 *
 * Decision: record 16kHz PCM16 mono on-device and resample to 24kHz PCM16 mono.
 * Frame cadence: 20ms.
 */
object SttAudioFormat {
    const val INPUT_SAMPLE_RATE_HZ: Int = 16_000
    const val OUTPUT_SAMPLE_RATE_HZ: Int = 24_000

    const val CHANNELS: Int = 1
    const val BYTES_PER_SAMPLE: Int = 2 // PCM16

    const val FRAME_MS: Int = 20

    // 16kHz * 20ms = 320 samples
    const val INPUT_FRAME_SAMPLES: Int = (INPUT_SAMPLE_RATE_HZ * FRAME_MS) / 1000
    const val INPUT_FRAME_BYTES: Int = INPUT_FRAME_SAMPLES * BYTES_PER_SAMPLE

    // 24kHz * 20ms = 480 samples
    const val OUTPUT_FRAME_SAMPLES: Int = (OUTPUT_SAMPLE_RATE_HZ * FRAME_MS) / 1000
    const val OUTPUT_FRAME_BYTES: Int = OUTPUT_FRAME_SAMPLES * BYTES_PER_SAMPLE
}
