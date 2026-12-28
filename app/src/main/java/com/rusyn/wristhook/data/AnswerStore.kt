package com.rusyn.wristhook.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class Answer(val seq: Long, val note: String, val conv: String, val from: String, val short: String, val full: String, val at: Long)

/** What `GET /v1/inbox` said. [nextCheckS] is null when nothing is waiting for an answer. */
data class Inbox(val next: Long, val answers: List<Answer>, val failed: List<String>, val waiting: Boolean, val nextCheckS: Long?) {
    companion object {
        fun parse(text: String): Inbox {
            val o = JSONObject(text)
            val answers = o.getJSONArray("answers").objects().map(::answer)
            val pending = o.getJSONArray("pending").objects()
            return Inbox(
                next = o.getLong("next"),
                answers = answers,
                failed = pending.filter { it.optString("state") == "failed" }.map { it.getString("note") },
                waiting = pending.any { it.optString("state") != "failed" },
                nextCheckS = if (o.isNull("next_check_s")) null else o.getLong("next_check_s"),
            )
        }
    }
}

/**
 * Answers received so far, and which notes still wait for one. One small JSON file, written to a temporary
 * name and renamed, so a crash leaves the old or the new version.
 */
class AnswerStore(private val file: File) {

    data class State(
        val since: Long = 0,
        val answers: List<Answer> = emptyList(),      // newest first
        val waitingSince: Long? = null,               // when the newest unanswered note was sent
        val toldFailed: List<String> = emptyList(),   // failures he has already been told about
    )

    /** What is new to him in an inbox reply. */
    data class News(val answers: List<Answer>, val failures: Int)

    fun load(): State = synchronized(LOCK) {
        val o = runCatching { JSONObject(file.readText()) }.getOrNull() ?: return State()
        runCatching {
            State(
                since = o.getLong("since"),
                answers = o.getJSONArray("answers").objects().map(::answer),
                waitingSince = if (o.isNull("waitingSince")) null else o.getLong("waitingSince"),
                toldFailed = o.getJSONArray("toldFailed").let { a -> List(a.length()) { a.getString(it) } },
            )
        }.getOrDefault(State())
    }

    fun noteSent(now: Long) = synchronized(LOCK) { save(load().copy(waitingSince = now)) }

    /**
     * Files an inbox reply and says what he has not seen yet. Two overlapping checks report each answer once.
     * A fresh install that has sent nothing takes in old answers without calling them news.
     */
    fun accept(inbox: Inbox): News = synchronized(LOCK) {
        val s = load()
        val fresh = inbox.answers.filter { it.seq > s.since }
        val failed = inbox.failed.filterNot { it in s.toldFailed }
        save(
            State(
                since = maxOf(s.since, inbox.next),
                answers = (fresh.sortedByDescending { it.seq } + s.answers).take(MAX_KEPT),
                waitingSince = if (inbox.waiting) s.waitingSince else null,
                toldFailed = (failed + s.toldFailed).take(MAX_KEPT),
            )
        )
        if (s.since == 0L && s.waitingSince == null) News(emptyList(), 0) else News(fresh, failed.size)
    }

    private fun save(s: State) {
        val o = JSONObject()
            .put("since", s.since)
            .put("waitingSince", s.waitingSince ?: JSONObject.NULL)
            .put("toldFailed", JSONArray(s.toldFailed))
            .put("answers", JSONArray(s.answers.map { a ->
                JSONObject().put("seq", a.seq).put("note", a.note).put("conv", a.conv).put("short", a.short).put("full", a.full)
                    .put("at", a.at).put("from", JSONObject().put("name", a.from))
            }))
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText(o.toString())
        if (!tmp.renameTo(file)) {
            file.writeText(o.toString())
            tmp.delete()
        }
    }

    companion object {
        const val MAX_KEPT = 20
        private val LOCK = Any()

        fun forApp(context: Context) = AnswerStore(File(context.filesDir, "answers.json"))

        /**
         * Seconds until the next look, from the age of the newest unanswered note. The server sends the same ladder
         * as `next_check_s`; this copy covers a check that could not reach it. Null: stop, the next app open looks.
         */
        fun nextCheckS(ageMs: Long): Long? {
            val s = ageMs / 1000
            return longArrayOf(45, 120, 300, 900, 2700, 7200, 21600).firstOrNull { s < it - 5 }?.let { maxOf(15, it - s) }
        }
    }
}

private fun JSONArray.objects(): List<JSONObject> = List(length()) { getJSONObject(it) }

private fun answer(o: JSONObject) = Answer(
    seq = o.getLong("seq"),
    note = o.getString("note"),
    conv = o.getString("conv"),
    from = o.getJSONObject("from").getString("name"),
    short = o.getString("short"),
    full = o.optString("full"),
    at = o.optLong("at"),
)
