package com.jackassistant.app.voice

import android.util.Log
import java.util.ArrayDeque
import kotlin.math.ceil

/**
 * Lightweight in-process latency telemetry with rolling percentile summaries.
 */
object LatencyTelemetry {
    private const val TAG = "LatencyTelemetry"
    private const val MAX_SAMPLES_PER_METRIC = 200
    private const val LOG_EVERY_SAMPLES = 10

    private val lock = Any()
    private val metricSamples = linkedMapOf<String, ArrayDeque<Long>>()
    private val metricCount = linkedMapOf<String, Int>()

    data class Snapshot(
        val metric: String,
        val sampleCount: Int,
        val totalCount: Int,
        val minMs: Long,
        val p50Ms: Long,
        val p90Ms: Long,
        val p95Ms: Long,
        val maxMs: Long,
    )

    fun record(metric: String, valueMs: Long) {
        if (metric.isBlank()) return
        if (valueMs < 0L) return

        val shouldLog: Boolean
        synchronized(lock) {
            val buf = metricSamples.getOrPut(metric) { ArrayDeque() }
            buf.addLast(valueMs)
            while (buf.size > MAX_SAMPLES_PER_METRIC) {
                buf.removeFirst()
            }

            val count = (metricCount[metric] ?: 0) + 1
            metricCount[metric] = count
            shouldLog = (count % LOG_EVERY_SAMPLES == 0)
        }

        if (shouldLog) {
            logSummary(metric)
        }
    }

    fun logSummary(metric: String) {
        val (snapshot, totalCount) = synchronized(lock) {
            Pair(
                metricSamples[metric]?.toList().orEmpty(),
                metricCount[metric] ?: 0,
            )
        }
        if (snapshot.isEmpty()) return

        val sorted = snapshot.sorted()
        val p50 = percentile(sorted, 0.50)
        val p90 = percentile(sorted, 0.90)
        val p95 = percentile(sorted, 0.95)
        val min = sorted.first()
        val max = sorted.last()

        Log.d(
            TAG,
            "metric=$metric n=${sorted.size} total=$totalCount min=${min}ms p50=${p50}ms p90=${p90}ms p95=${p95}ms max=${max}ms",
        )
    }

    fun snapshots(): List<Snapshot> = synchronized(lock) {
        metricSamples.mapNotNull { (metric, deque) ->
            val values = deque.toList()
            if (values.isEmpty()) return@mapNotNull null

            val sorted = values.sorted()
            Snapshot(
                metric = metric,
                sampleCount = sorted.size,
                totalCount = metricCount[metric] ?: sorted.size,
                minMs = sorted.first(),
                p50Ms = percentile(sorted, 0.50),
                p90Ms = percentile(sorted, 0.90),
                p95Ms = percentile(sorted, 0.95),
                maxMs = sorted.last(),
            )
        }
    }

    fun resetAll() {
        synchronized(lock) {
            metricSamples.clear()
            metricCount.clear()
        }
        Log.d(TAG, "telemetry_reset all_metrics_cleared=true")
    }

    private fun percentile(sorted: List<Long>, p: Double): Long {
        if (sorted.isEmpty()) return 0L
        val idx = ceil((sorted.size - 1) * p).toInt().coerceIn(0, sorted.lastIndex)
        return sorted[idx]
    }
}
