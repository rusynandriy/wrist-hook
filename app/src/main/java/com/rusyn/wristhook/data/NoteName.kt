package com.rusyn.wristhook.data

import java.util.UUID

/**
 * A note's ids live in its file name (`note-<millis>_<note>_<conv>.m4a`), so they survive every move between
 * recording, outbox, held takes and undo without a second file that could go missing.
 *
 * - note: made once, before the first upload attempt. Retries send the same id, so the server stores one copy.
 * - conv: the conversation. A reply reuses the one it answers; anything else starts a new one.
 */
data class NoteName(val recordedAt: Long, val note: String, val conv: String) {

    val fileName get() = "note-${recordedAt}_${note}_$conv.m4a"

    companion object {
        private const val ID = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"
        private val NAME = Regex("note-(\\d+)_($ID)_($ID)\\.m4a")
        private val UUID_ONLY = Regex(ID)

        fun isId(value: String?): Boolean = value != null && UUID_ONLY.matches(value)

        fun create(conv: String?, now: Long = System.currentTimeMillis()) = NoteName(
            recordedAt = now,
            note = UUID.randomUUID().toString(),
            conv = conv?.takeIf(::isId) ?: UUID.randomUUID().toString(),
        )

        /** Ids of any note file. Files from builds before ids get stable ones derived from their name. */
        fun of(fileName: String): NoteName {
            NAME.matchEntire(fileName)?.destructured?.let { (at, note, conv) ->
                return NoteName(at.toLong(), note, conv)
            }
            val at = Regex("note-(\\d+)").find(fileName)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            fun derived(kind: String) = UUID.nameUUIDFromBytes("$kind:$fileName".toByteArray()).toString()
            return NoteName(at, derived("note"), derived("conv"))
        }
    }
}
