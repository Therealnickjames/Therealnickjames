package com.jackassistant.app.voice

import android.content.Context
import com.jackassistant.app.network.ConversationTurn
import org.json.JSONArray
import org.json.JSONObject

class ConversationContextStore(
    appContext: Context,
) {

    private val prefs = appContext.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun loadRecentTurns(
        maxTurns: Int = DEFAULT_MAX_TURNS,
        inactivityTtlMs: Long = DEFAULT_INACTIVITY_TTL_MS,
    ): List<ConversationTurn> {
        val now = System.currentTimeMillis()
        val lastUpdatedAtMs = prefs.getLong(KEY_LAST_UPDATED_AT_MS, 0L)

        if (lastUpdatedAtMs <= 0L) {
            clear()
            return emptyList()
        }

        if (now - lastUpdatedAtMs > inactivityTtlMs) {
            clear()
            return emptyList()
        }

        val raw = prefs.getString(KEY_TURNS_JSON, null).orEmpty()
        if (raw.isBlank()) {
            clear()
            return emptyList()
        }

        return try {
            val arr = JSONArray(raw)
            val parsed = ArrayList<ConversationTurn>(arr.length())

            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val role = obj.optString("role").trim()
                val content = obj.optString("content").trim()

                if (role.isBlank() || content.isBlank()) continue
                parsed.add(ConversationTurn(role = role, content = content))
            }

            parsed.takeLast(maxTurns.coerceAtLeast(1))
        } catch (_: Throwable) {
            clear()
            emptyList()
        }
    }

    fun persistTurns(
        turns: Collection<ConversationTurn>,
        maxTurns: Int = DEFAULT_MAX_TURNS,
    ) {
        val capped = turns.toList().takeLast(maxTurns.coerceAtLeast(1))
        val arr = JSONArray()

        for (turn in capped) {
            val role = turn.role.trim()
            val content = turn.content.trim()
            if (role.isBlank() || content.isBlank()) continue

            arr.put(
                JSONObject()
                    .put("role", role as Any)
                    .put("content", content as Any),
            )
        }

        if (arr.length() == 0) {
            clear()
            return
        }

        prefs.edit()
            .putString(KEY_TURNS_JSON, arr.toString())
            .putLong(KEY_LAST_UPDATED_AT_MS, System.currentTimeMillis())
            .apply()
    }

    fun clear() {
        prefs.edit()
            .remove(KEY_TURNS_JSON)
            .remove(KEY_LAST_UPDATED_AT_MS)
            .apply()
    }

    private companion object {
        const val PREF_NAME = "voice_conversation_context"
        const val KEY_TURNS_JSON = "turns_json"
        const val KEY_LAST_UPDATED_AT_MS = "last_updated_at_ms"

        const val DEFAULT_MAX_TURNS = 20
        const val DEFAULT_INACTIVITY_TTL_MS = 30L * 60L * 1000L
    }
}
