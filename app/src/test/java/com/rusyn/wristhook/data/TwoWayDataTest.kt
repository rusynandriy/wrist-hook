package com.rusyn.wristhook.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class TwoWayDataTest {

    @get:Rule val tmp = TemporaryFolder()

    private val conv = "0a0a0a0a-1111-4222-8333-444444444444"
    private fun reply(next: Long, answers: String = "", pending: String = "", check: String = "null") =
        Inbox.parse("""{"ok":true,"next":$next,"answers":[$answers],"pending":[$pending],"next_check_s":$check}""")
    private fun answer(seq: Long, short: String = "Ships Tuesday.") =
        """{"seq":$seq,"note":"n$seq","conv":"$conv","from":{"agent":"cumulus","name":"Covfefe"},"short":"$short","full":"Long","at":1}"""

    @Test fun `ids survive a round trip through the file name and undo`() {
        val made = NoteName.create(conv, now = 1798434000000)
        assertEquals(conv, made.conv)
        assertEquals(made, NoteName.of(made.fileName))

        val held = HeldTakes(tmp.newFolder())
        val take = held.hold(File(tmp.newFolder(), made.fileName).apply { writeText("x") })!!
        assertEquals(made, NoteName.of(held.release(take, tmp.newFolder())!!.name))
    }

    @Test fun `a new note gets a new conversation, and junk is not a conversation`() {
        assertNotEquals(NoteName.create(null).conv, NoteName.create(null).conv)
        assertTrue(NoteName.isId(NoteName.create("../../etc").conv))
    }

    @Test fun `notes from older builds keep the same ids on every retry`() {
        val a = NoteName.of("note-1790000000000.m4a")
        assertEquals(a, NoteName.of("note-1790000000000.m4a"))
        assertEquals(1790000000000, a.recordedAt)
        assertTrue(NoteName.isId(a.note) && NoteName.isId(a.conv) && a.note != a.conv)
    }

    @Test fun `an answer is news once and waiting ends with it`() {
        val store = AnswerStore(File(tmp.root, "a.json"))
        store.noteSent(5)
        assertTrue(store.accept(reply(0, pending = """{"note":"n1","state":"working"}""", check = "75")).answers.isEmpty())
        assertEquals(5L, store.load().waitingSince)
        assertEquals("Ships Tuesday.", store.accept(reply(7, answer(7))).answers.single().short)
        assertTrue(store.accept(reply(7, answer(7))).answers.isEmpty())
        val s = AnswerStore(File(tmp.root, "a.json")).load()
        assertEquals(7L, s.since)
        assertEquals("Covfefe", s.answers.single().from)
        assertNull(s.waitingSince)
    }

    @Test fun `a failure is told once`() {
        val store = AnswerStore(File(tmp.root, "f.json"))
        store.noteSent(1)
        val failed = reply(0, pending = """{"note":"n9","state":"failed"}""")
        assertEquals(1, store.accept(failed).failures)
        assertEquals(0, store.accept(failed).failures)
    }

    @Test fun `a fresh install files old answers without buzzing for them`() {
        val store = AnswerStore(File(tmp.root, "n.json"))
        assertTrue(store.accept(reply(9, answer(8) + "," + answer(9))).answers.isEmpty())
        assertEquals(2, store.load().answers.size)
        store.noteSent(1)
        assertEquals(1, store.accept(reply(10, answer(10))).answers.size)
    }

    @Test fun `only the newest answers are kept, and a broken file is not fatal`() {
        val f = File(tmp.root, "b.json").apply { writeText("{oops") }
        val store = AnswerStore(f)
        assertEquals(0L, store.load().since)
        store.accept(reply(30, (1L..30L).joinToString(",") { answer(it) }))
        assertEquals(AnswerStore.MAX_KEPT, store.load().answers.size)
        assertEquals(30L, store.load().answers.first().seq)
    }

    @Test fun `looks are few and then stop`() {
        val looks = generateSequence(0L) { age -> AnswerStore.nextCheckS(age)?.let { age + it * 1000 } }.toList()
        assertEquals(listOf(0L, 45, 120, 300, 900, 2700, 7200, 21600), looks.map { it / 1000 })
        assertNull(AnswerStore.nextCheckS(21_600_000))
    }
}
