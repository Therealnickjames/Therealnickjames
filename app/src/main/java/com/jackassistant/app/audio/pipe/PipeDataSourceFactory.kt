package com.jackassistant.app.audio.pipe

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener

/**
 * Routes pipe://tts/<id> URIs to [PipeDataSource], delegating everything else.
 */
@UnstableApi
class PipeDataSourceFactory(
    private val delegate: DataSource.Factory,
) : DataSource.Factory {

    override fun createDataSource(): DataSource {
        // Decision is made at open-time (DataSpec contains the URI).
        return RoutingDataSource(delegate)
    }

    private class RoutingDataSource(
        private val delegateFactory: DataSource.Factory,
    ) : DataSource {

        private var active: DataSource? = null
        private val listeners = ArrayList<TransferListener>(1)

        override fun addTransferListener(transferListener: TransferListener) {
            listeners.add(transferListener)
            active?.addTransferListener(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long {
            val uri: Uri = dataSpec.uri

            val ds = if (uri.scheme == "pipe" && uri.host == "tts") {
                PipeDataSource()
            } else {
                delegateFactory.createDataSource()
            }

            listeners.forEach { ds.addTransferListener(it) }
            active = ds
            return ds.open(dataSpec)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            return (active ?: throw IllegalStateException("DataSource not opened")).read(buffer, offset, length)
        }

        override fun getUri(): Uri? = active?.uri

        override fun getResponseHeaders(): MutableMap<String, MutableList<String>> {
            return active?.responseHeaders ?: mutableMapOf()
        }

        override fun close() {
            active?.close()
            active = null
        }
    }
}
