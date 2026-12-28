package io.github.livetranslate

import android.util.AtomicFile
import android.util.Base64
import android.util.Log
import io.github.livetranslate.core.Diarizer
import io.github.livetranslate.core.Utterance
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

/** Everything needed to go on with a conversation: what was said, and by which voices. */
class Conversation(
    val messages: List<Message>,
    val names: Map<Int, String>,
    /** In order of appearance. */
    val speakers: List<Int>,
    val voices: Diarizer.Snapshot,
)

/**
 * Keeps the current conversation in the app's private storage, so that it survives quitting the app.
 * Other apps cannot read it, and it is excluded from backups.
 */
class ConversationStore(file: File) {
    private val file = AtomicFile(file) // a crash while writing leaves the previous version intact

    fun save(conversation: Conversation) {
        if (conversation.messages.isEmpty()) {
            file.delete()
            return
        }
        val out = try {
            file.startWrite()
        } catch (e: IOException) {
            Log.w("ConversationStore", "Cannot save", e)
            return
        }
        try {
            out.write(encode(conversation).toString().toByteArray())
            file.finishWrite(out)
        } catch (e: IOException) {
            Log.w("ConversationStore", "Cannot save", e)
            file.failWrite(out)
        }
    }

    /** Null when there is nothing to continue, or when the file cannot be understood. */
    fun load(): Conversation? = try {
        decode(JSONObject(file.readFully().decodeToString()))
    } catch (_: IOException) {
        null
    } catch (e: JSONException) {
        Log.w("ConversationStore", "Unreadable conversation", e)
        null
    }

    private fun encode(c: Conversation) = JSONObject()
        .put("messages", JSONArray(c.messages.map { m ->
            JSONObject().put("src", m.utterance.src).put("tgt", m.utterance.tgt).put("text", m.utterance.text)
                .put("translation", m.utterance.translation).put("uncertain", m.utterance.uncertain)
                .put("latency", m.utterance.latencySeconds).put("speaker", m.speaker)
        }))
        .put("speakers", JSONArray(c.speakers.map { id -> JSONObject().put("id", id).putOpt("name", c.names[id]) }))
        .put("next_speaker", c.voices.nextId)
        .put("voices", JSONArray(c.voices.voices.map { v ->
            val bytes = ByteBuffer.allocate(4 * v.sum.size).also { it.asFloatBuffer().put(v.sum) }.array()
            JSONObject().put("id", v.id).put("print", Base64.encodeToString(bytes, Base64.NO_WRAP))
                .put("languages", JSONObject(v.langs))
        }))

    private fun decode(json: JSONObject): Conversation {
        val speakers = json.getJSONArray("speakers").objects()
        return Conversation(
            messages = json.getJSONArray("messages").objects().mapIndexed { i, m ->
                val speaker = m.getInt("speaker")
                Message(i + 1L, Utterance(m.getString("src"), m.getString("tgt"), m.getString("text"),
                    m.getString("translation"), speaker, m.getBoolean("uncertain"), m.getDouble("latency")), speaker)
            },
            names = speakers.filter { it.has("name") }.associate { it.getInt("id") to it.getString("name") },
            speakers = speakers.map { it.getInt("id") },
            voices = Diarizer.Snapshot(
                nextId = json.getInt("next_speaker"),
                voices = json.getJSONArray("voices").objects().map { v ->
                    val floats = ByteBuffer.wrap(Base64.decode(v.getString("print"), Base64.NO_WRAP)).asFloatBuffer()
                    val langs = v.getJSONObject("languages")
                    Diarizer.SavedVoice(v.getInt("id"), FloatArray(floats.remaining()).also { floats.get(it) },
                        langs.keys().asSequence().associateWith { langs.getInt(it) })
                },
            ),
        )
    }

    private fun JSONArray.objects() = List(length()) { getJSONObject(it) }
}
