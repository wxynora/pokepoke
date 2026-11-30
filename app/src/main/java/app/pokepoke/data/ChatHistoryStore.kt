package app.pokepoke.data

import android.content.Context
import app.pokepoke.core.ChatEntry
import app.pokepoke.core.TouchAction
import app.pokepoke.core.TouchGesture
import app.pokepoke.core.TouchTool
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * The conversation, saved as one JSON file in the app's private storage (`files/chat/history.json`).
 * Notices, typed lines, replies and error lines are kept; a reply still streaming is never written.
 * Writes go to a temporary file first and are then renamed over the old one, so a crash can't leave half a file.
 */
class ChatHistoryStore(context: Context) {
    private val file = File(File(context.filesDir, "chat").apply { mkdirs() }, "history.json")
    private val meta = context.getSharedPreferences("chat_meta", Context.MODE_PRIVATE)

    /** Last seq taken from the custom backend's proactive-message stream, per backend URL. */
    fun sessionSeq(key: String): Int = meta.getInt("session_seq_$key", 0)

    fun saveSessionSeq(key: String, seq: Int) {
        meta.edit().putInt("session_seq_$key", seq).apply()
    }

    /** Last notice id taken from the MCP bridge's app stream, per bridge. */
    fun bridgeNoticeId(key: String): Int = meta.getInt("bridge_notice_$key", 0)

    fun saveBridgeNoticeId(key: String, id: Int) {
        meta.edit().putInt("bridge_notice_$key", id).apply()
    }

    @Synchronized
    fun load(): List<ChatEntry> {
        if (!file.exists()) return emptyList()
        val array = runCatching { JSONArray(file.readText()) }.getOrElse { return emptyList() }
        return (0 until array.length()).mapNotNull { index ->
            runCatching {
                val item = array.getJSONObject(index)
                ChatEntry(
                    id = item.getString("id"),
                    kind = ChatEntry.Kind.valueOf(item.getString("kind")),
                    text = item.getString("text"),
                    atMillis = item.getLong("at"),
                    promptText = item.optString("prompt").takeIf { item.has("prompt") },
                    touches = item.optJSONArray("touches")?.let { list ->
                        (0 until list.length()).mapNotNull { i ->
                            runCatching {
                                val t = list.getJSONObject(i)
                                TouchAction(
                                    gesture = TouchGesture.valueOf(t.getString("gesture")),
                                    from = t.optString("from").takeIf { t.has("from") },
                                    to = t.optString("to").takeIf { t.has("to") },
                                    tool = TouchTool.valueOf(t.getString("tool")),
                                    id = t.optString("id").ifEmpty { "t$i" },
                                )
                            }.getOrNull()
                        }
                    }.orEmpty(),
                )
            }.getOrNull()
        }
    }

    @Synchronized
    fun save(entries: List<ChatEntry>) {
        val array = JSONArray()
        entries.filterNot { it.streaming || it.text.isBlank() }.takeLast(MAX_ENTRIES).forEach { entry ->
            array.put(JSONObject().apply {
                put("id", entry.id)
                put("kind", entry.kind.name)
                put("text", entry.text)
                put("at", entry.atMillis)
                entry.promptText?.let { put("prompt", it) }
                if (entry.touches.isNotEmpty()) put("touches", JSONArray().apply {
                    entry.touches.forEach { t ->
                        put(JSONObject().put("id", t.id).put("tool", t.tool.name).put("gesture", t.gesture.name)
                            .apply { t.from?.let { put("from", it) }; t.to?.let { put("to", it) } })
                    }
                })
            })
        }
        val temp = File(file.parentFile, "history.json.tmp")
        temp.writeText(array.toString())
        if (!temp.renameTo(file)) {
            file.delete()
            temp.renameTo(file)
        }
    }

    @Synchronized
    fun clear() {
        file.delete()
    }

    private companion object {
        /** Kept on disk; only the most recent turns are sent to the AI (see buildTurns). */
        const val MAX_ENTRIES = 2000
    }
}
