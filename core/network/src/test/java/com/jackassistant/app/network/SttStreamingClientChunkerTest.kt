package com.jackassistant.app.network

import com.jackassistant.app.audio.SttAudioFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SttStreamingClientChunkerTest {

    @Test
    fun `chunker emits exact 20ms frames`() {
        val frameBytes = SttAudioFormat.INPUT_FRAME_BYTES
        val chunker = SttStreamingClient.Pcm16FrameChunker(frameBytes = frameBytes)

        // 3 full frames + a tail.
        val tail = 123
        val input = ByteArray(frameBytes * 3 + tail) { i -> (i % 251).toByte() }

        // Feed in intentionally weird chunk sizes.
        val splits = intArrayOf(1, 7, 13, 999, 2, 0, 512, 2048)
        var pos = 0
        var si = 0
        while (pos < input.size) {
            val want = splits[si % splits.size].coerceAtLeast(1)
            val n = minOf(want, input.size - pos)
            chunker.push(input.copyOfRange(pos, pos + n))
            pos += n
            si++
        }

        val frames = mutableListOf<ByteArray>()
        while (true) {
            val f = chunker.popFrameOrNull() ?: break
            frames.add(f)
        }

        assertEquals(3, frames.size)
        frames.forEach { assertEquals(frameBytes, it.size) }

        // Verify byte-for-byte correctness for emitted frames.
        val joined = frames.fold(ByteArray(0)) { acc, b -> acc + b }
        assertEquals(frameBytes * 3, joined.size)
        for (i in joined.indices) {
            assertEquals("byte[$i]", input[i], joined[i])
        }

        // Tail should remain buffered; no more full frames.
        assertNull(chunker.popFrameOrNull())
    }
}
