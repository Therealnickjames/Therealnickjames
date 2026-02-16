package com.jackassistant.app.audio.pipe

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.IOException
import okio.BufferedSource
import okio.buffer

/**
 * ExoPlayer [DataSource] that reads from an in-memory okio pipe registered in [PipeRegistry].
 *
 * URI format: pipe://tts/<pipeId>
 */
@UnstableApi
class PipeDataSource : BaseDataSource(/* isNetwork= */ false) {

    private var pipeId: String? = null
    private var uri: Uri? = null
    private var source: BufferedSource? = null

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)

        val u = dataSpec.uri
        uri = u

        val id = extractPipeId(u)
        pipeId = id

        // Forward-only, non-seekable reads.
        if (dataSpec.position != 0L) {
            throw IOException("pipe DataSource does not support seeking (position=${dataSpec.position})")
        }

        val claimed = PipeRegistry.claimSource(id)
            ?: throw IOException("Pipe not found or already claimed: $u")

        source = claimed.buffer()

        transferStarted(dataSpec)
        return C.LENGTH_UNSET.toLong()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        val s = source ?: return C.RESULT_END_OF_INPUT

        val read = try {
            s.read(buffer, offset, length)
        } catch (t: Throwable) {
            throw IOException("Pipe read failed", t)
        }

        return if (read == -1) {
            C.RESULT_END_OF_INPUT
        } else {
            bytesTransferred(read)
            read
        }
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        val id = pipeId
        pipeId = null
        uri = null

        try {
            source?.close()
        } catch (_: Throwable) {
        } finally {
            source = null
        }

        if (id != null) {
            // Best-effort cleanup; writer closes sink separately.
            PipeRegistry.closeAndRemove(id)
        }

        transferEnded()
    }

    private fun extractPipeId(uri: Uri): String {
        // pipe://tts/<id>
        if (uri.scheme != "pipe") throw IOException("Unsupported scheme: ${uri.scheme}")
        if (uri.host != "tts") throw IOException("Unsupported pipe host: ${uri.host}")
        val path = uri.path?.removePrefix("/")
        if (path.isNullOrBlank()) throw IOException("Missing pipe id: $uri")
        return path
    }

    class Factory : DataSource.Factory {
        override fun createDataSource(): DataSource = PipeDataSource()
    }
}
