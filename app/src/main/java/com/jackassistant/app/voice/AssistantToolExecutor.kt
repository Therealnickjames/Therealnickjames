package com.jackassistant.app.voice

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.SystemClock
import android.provider.CalendarContract
import android.util.Log
import android.view.KeyEvent
import com.jackassistant.app.data.repository.MarkdownNoteStore
import com.jackassistant.app.network.ClaudeStreamingClient
import com.jackassistant.app.service.TimerAlarmReceiver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

class AssistantToolExecutor(
    appContext: Context,
    private val httpClient: OkHttpClient,
    private val tag: String = "AssistantToolExecutor",
) {

    private val appContext = appContext.applicationContext
    private val markdownNoteStore = MarkdownNoteStore(this.appContext)

    suspend fun executeForClaude(toolUses: List<ClaudeStreamingClient.ToolUse>): List<ClaudeStreamingClient.ToolResult> {
        if (toolUses.isEmpty()) return emptyList()

        val results = ArrayList<ClaudeStreamingClient.ToolResult>(toolUses.size)
        for (tool in toolUses) {
            val content = try {
                executeOne(tool)
            } catch (t: Throwable) {
                Log.w(tag, "Tool execution failed for ${tool.name}", t)
                "${tool.name} failed"
            }

            results.add(
                ClaudeStreamingClient.ToolResult(
                    toolUseId = tool.id,
                    content = content,
                ),
            )
        }

        return results
    }

    suspend fun executeAll(toolUses: List<ClaudeStreamingClient.ToolUse>): String {
        if (toolUses.isEmpty()) return ""

        val summaries = ArrayList<String>(toolUses.size)
        val results = executeForClaude(toolUses)
        for (result in results) {
            val summary = result.content.trim()
            if (summary.isNotBlank()) summaries.add(summary)
        }

        return summaries.joinToString(separator = ". ")
    }

    private suspend fun executeOne(tool: ClaudeStreamingClient.ToolUse): String {
        val input = runCatching { JSONObject(tool.inputJson) }.getOrElse { JSONObject() }

        return when (tool.name) {
            "set_timer" -> setTimer(input)
            "send_text" -> sendText(input)
            "check_weather" -> checkWeather(input)
            "create_calendar_event" -> createCalendarEvent(input)
            "control_media" -> controlMedia(input)
            "share_last_conversation" -> shareLastConversation(input)
            else -> "Unsupported tool ${tool.name}"
        }
    }

    private fun setTimer(input: JSONObject): String {
        val seconds = when {
            input.has("seconds") -> input.optLong("seconds", 0L)
            input.has("minutes") -> input.optLong("minutes", 0L) * 60L
            else -> 0L
        }.coerceIn(1L, 24L * 60L * 60L)

        if (seconds <= 0L) return "Timer duration missing"

        val label = input.optString("label").ifBlank { "Timer" }
        val triggerAtElapsed = SystemClock.elapsedRealtime() + seconds * 1000L

        val intent = Intent(appContext, TimerAlarmReceiver::class.java).apply {
            putExtra(TimerAlarmReceiver.EXTRA_LABEL, label)
        }
        val requestCode = (System.currentTimeMillis() % Int.MAX_VALUE).toInt()
        val pendingIntent = PendingIntent.getBroadcast(
            appContext,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val alarmManager = appContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        alarmManager.setExactAndAllowWhileIdle(
            AlarmManager.ELAPSED_REALTIME_WAKEUP,
            triggerAtElapsed,
            pendingIntent,
        )

        return "Set $label for ${seconds}s"
    }

    private fun sendText(input: JSONObject): String {
        val to = input.optString("to").trim()
        val body = input.optString("body").trim()
        if (to.isBlank()) return "Text recipient missing"

        val intent = Intent(Intent.ACTION_SENDTO).apply {
            data = Uri.parse("smsto:${Uri.encode(to)}")
            putExtra("sms_body", body)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        appContext.startActivity(intent)
        return "Opened text message to $to"
    }

    private suspend fun checkWeather(input: JSONObject): String = withContext(Dispatchers.IO) {
        val lat = input.optDouble("latitude", Double.NaN)
        val lon = input.optDouble("longitude", Double.NaN)
        val city = input.optString("city").trim()

        val (resolvedLat, resolvedLon, resolvedName) = if (!lat.isNaN() && !lon.isNaN()) {
            Triple(lat, lon, if (city.isNotBlank()) city else "your location")
        } else if (city.isNotBlank()) {
            resolveCity(city)
        } else {
            return@withContext "Weather needs a city or latitude/longitude"
        }

        val url = "https://api.open-meteo.com/v1/forecast?latitude=$resolvedLat&longitude=$resolvedLon&current=temperature_2m,weather_code,wind_speed_10m"
        val req = Request.Builder().url(url).get().build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@withContext "Weather unavailable right now"
            val body = resp.body?.string().orEmpty()
            val json = JSONObject(body)
            val current = json.optJSONObject("current") ?: return@withContext "Weather unavailable right now"
            val temp = current.optDouble("temperature_2m", Double.NaN)
            val wind = current.optDouble("wind_speed_10m", Double.NaN)
            val code = current.optInt("weather_code", -1)
            if (temp.isNaN()) return@withContext "Weather unavailable right now"

            val condition = weatherCodeSummary(code)
            return@withContext "In $resolvedName it's ${temp.toInt()}°C, $condition, wind ${wind.toInt()} km/h"
        }
    }

    private fun createCalendarEvent(input: JSONObject): String {
        val title = input.optString("title").ifBlank { "New event" }
        val startMs = input.optLong("start_time_ms", 0L)
        val endMs = input.optLong("end_time_ms", 0L)
        if (startMs <= 0L) return "Calendar event needs start_time_ms"

        val intent = Intent(Intent.ACTION_INSERT).apply {
            data = CalendarContract.Events.CONTENT_URI
            putExtra(CalendarContract.Events.TITLE, title)
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startMs)
            if (endMs > startMs) {
                putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endMs)
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        appContext.startActivity(intent)
        return "Opened calendar event form for $title"
    }

    private fun controlMedia(input: JSONObject): String {
        val command = input.optString("command").lowercase().trim()
        val keyCode = when (command) {
            "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
            "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
            "toggle", "play_pause" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            "next", "skip" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "previous", "prev", "back" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            else -> return "Unknown media command"
        }

        val am = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))

        return "Sent media command $command"
    }

    private fun shareLastConversation(input: JSONObject): String {
        val latest = markdownNoteStore.search(limit = 1).firstOrNull()
            ?: return "No saved conversation is available to share yet"

        val includeJackReply = input.optBoolean("include_jack_reply", true)

        val shareText = buildString {
            appendLine("Jack conversation")
            appendLine("Topic: ${latest.topic}")
            appendLine("Date: ${latest.isoDate}")
            appendLine()
            appendLine("You: ${latest.transcriptInPreview}")
            if (includeJackReply) {
                appendLine()
                appendLine("Jack: ${latest.transcriptOutPreview}")
            }
        }.trim()

        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Jack conversation")
            putExtra(Intent.EXTRA_TEXT, shareText)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        val chooser = Intent.createChooser(shareIntent, "Share last conversation").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        appContext.startActivity(chooser)

        return "Opened share sheet for your latest conversation"
    }

    private fun weatherCodeSummary(code: Int): String {
        return when (code) {
            0 -> "clear"
            1, 2, 3 -> "partly cloudy"
            45, 48 -> "foggy"
            51, 53, 55, 56, 57 -> "drizzle"
            61, 63, 65, 66, 67 -> "rain"
            71, 73, 75, 77 -> "snow"
            80, 81, 82 -> "rain showers"
            85, 86 -> "snow showers"
            95, 96, 99 -> "thunderstorms"
            else -> "conditions code $code"
        }
    }

    private fun resolveCity(city: String): Triple<Double, Double, String> {
        val query = Uri.encode(city)
        val url = "https://geocoding-api.open-meteo.com/v1/search?name=$query&count=1"
        val req = Request.Builder().url(url).get().build()

        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return Triple(Double.NaN, Double.NaN, city)
            val body = resp.body?.string().orEmpty()
            val json = JSONObject(body)
            val results = json.optJSONArray("results") ?: return Triple(Double.NaN, Double.NaN, city)
            if (results.length() == 0) return Triple(Double.NaN, Double.NaN, city)

            val first = results.optJSONObject(0) ?: return Triple(Double.NaN, Double.NaN, city)
            val lat = first.optDouble("latitude", Double.NaN)
            val lon = first.optDouble("longitude", Double.NaN)
            val name = first.optString("name").ifBlank { city }
            if (lat.isNaN() || lon.isNaN()) return Triple(Double.NaN, Double.NaN, city)

            return Triple(lat, lon, name)
        }
    }
}
