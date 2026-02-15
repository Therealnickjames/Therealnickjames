package com.jackassistant.app.audio.pipe

import android.util.Log
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import okio.Pipe
import okio.Source

/**
 * Registry of in-memory okio [Pipe] instances for ExoPlayer.
 *
 * Producers create a pipe and write to [Pipe.sink].
 * Consumers (ExoPlayer DataSource) claim [Pipe.source] once by pipeId.
 */
internal object PipeRegistry {

    private const val TAG = "PipeRegistry"

    data class PipeHandle(
        val id: String,
        val pipe: Pipe,
    )

    private data class Entry(
        val pipe: Pipe,
        @Volatile var claimed: Boolean = false,
    )

    private val entries = ConcurrentHashMap<String, Entry>()

    fun create(maxBufferBytes: Long = 256L * 1024L): PipeHandle {
        val id = UUID.randomUUID().toString()
        val pipe = Pipe(maxBufferBytes)

        val prev = entries.putIfAbsent(id, Entry(pipe = pipe))
        check(prev == null) { "Pipe id collision: $id" }

        safeLogActiveCount(TAG)
        return PipeHandle(id = id, pipe = pipe)
    }

    /**
     * Claims and returns the [Source] for [id].
     *
     * Only one consumer may claim a pipe.
     */
    fun claimSource(id: String): Source? {
        val e = entries[id] ?: return null
        if (e.claimed) return null
        e.claimed = true
        return e.pipe.source
    }

    fun closeAndRemove(id: String) {
        val e = entries.remove(id) ?: return
        try {
            e.pipe.sink.close()
        } catch (_: Throwable) {
        }
        try {
            e.pipe.source.close()
        } catch (_: Throwable) {
        }
    }

    fun removeIfExists(id: String) {
        entries.remove(id)
    }

    fun debugActiveCount(): Int = entries.size

    fun safeLogActiveCount(tag: String) {
        try {
            Log.d(tag, "PipeRegistry active=${debugActiveCount()}")
        } catch (_: Throwable) {
        }
    }
}
