package com.jackassistant.app.audio

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Base64

class SttAudioFormatTest {

    @Test
    fun frameSizing_matchesProtocol() {
        assertEquals(320, SttAudioFormat.INPUT_FRAME_SAMPLES)
        assertEquals(640, SttAudioFormat.INPUT_FRAME_BYTES)

        assertEquals(480, SttAudioFormat.OUTPUT_FRAME_SAMPLES)
        assertEquals(960, SttAudioFormat.OUTPUT_FRAME_BYTES)
    }

    @Test
    fun base64Length_forOne24k20msFrame_isExpected() {
        // 960 bytes is divisible by 3, so base64 length should be exactly 960/3*4 = 1280.
        val bytes = ByteArray(SttAudioFormat.OUTPUT_FRAME_BYTES)
        val b64 = Base64.getEncoder().encodeToString(bytes)
        assertEquals(1280, b64.length)
    }
}
