package com.vanish.writer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionEngineTest {
    private fun engine(goal: Goal = Goal.Time(1), hardcore: Boolean = false) =
        SessionEngine(SessionConfig(goal, hardcore))

    @Test
    fun clockDoesNotRunBeforeFirstKeystroke() {
        val e = engine()
        e.tick(1_000_000)
        assertEquals(Status.WAITING, e.status)
    }

    @Test
    fun idleErasesEverything() {
        val e = engine()
        e.onTextChanged("hello", 0)
        e.tick(4_999)
        assertEquals("hello", e.text)
        e.tick(5_000)
        assertEquals(Status.ERASED, e.status)
        assertEquals("", e.text)
        assertFalse(e.onTextChanged("hello again", 5_001))
    }

    @Test
    fun deletingDoesNotResetIdleClock() {
        val e = engine()
        e.onTextChanged("hello", 0)
        e.onTextChanged("hell", 4_000)
        e.tick(5_000)
        assertEquals(Status.ERASED, e.status)
    }

    @Test
    fun timeGoalCompletes() {
        val e = engine()
        var text = ""
        for (second in 0..58) {
            text += "a"
            e.onTextChanged(text, second * 1_000L)
        }
        e.tick(60_000)
        assertEquals(Status.COMPLETED, e.status)
        assertEquals(text, e.text)
    }

    @Test
    fun longBackgroundGapErasesInsteadOfCompleting() {
        val e = engine()
        e.onTextChanged("a", 0)
        e.tick(120_000)
        assertEquals(Status.ERASED, e.status)
    }

    @Test
    fun wordGoalCompletesAndTextIsThenSafe() {
        val e = engine(Goal.Words(3))
        e.onTextChanged("one two", 0)
        assertEquals(Status.WRITING, e.status)
        e.onTextChanged("one two t", 100)
        assertEquals(Status.COMPLETED, e.status)
        e.tick(1_000_000)
        assertEquals("one two t", e.text)
    }

    @Test
    fun hardcoreLocksFinishedWordsButAllowsAutocorrect() {
        val e = engine(hardcore = true)
        assertTrue(e.onTextChanged("teh", 0))
        assertTrue(e.onTextChanged("the ", 100))
        assertFalse(e.onTextChanged("th", 200))
        assertTrue(e.onTextChanged("the cat", 300))
        assertEquals("the cat", e.text)
    }

    @Test
    fun dangerRisesAfterWarningDelay() {
        val e = engine()
        e.onTextChanged("a", 0)
        assertEquals(0f, e.danger(1_500), 0f)
        assertEquals(1f, e.danger(5_000), 0f)
    }

    @Test
    fun countsWordsInScriptsWithoutSpaces() {
        assertEquals(3, SessionEngine.countWords(" one  two\nthree "))
        assertEquals(4, SessionEngine.countWords("今天很好。"))
        assertEquals(5, SessionEngine.countWords("私は猫です。"))
        assertEquals(2, SessionEngine.countWords("안녕하세요 세계"))
        assertEquals(3, SessionEngine.countWords("用 Android 写"))
        assertTrue(SessionEngine.countWords("ฉันรักภาษาไทย") >= 1)
        assertEquals(0, SessionEngine.countWords(""))
    }

    @Test
    fun replacingLettersWhileComposingResetsIdleClock() {
        val e = engine()
        e.onTextChanged("ㅎ", 0)
        e.onTextChanged("하", 3_000)
        e.onTextChanged("한", 6_000)
        e.tick(10_000)
        assertEquals("한", e.text)
        val pinyin = engine()
        pinyin.onTextChanged("nihao", 0)
        pinyin.onTextChanged("你好", 4_000)
        pinyin.tick(8_000)
        assertEquals("你好", pinyin.text)
    }

    @Test
    fun hardcoreLocksLongTextWithoutSpaces() {
        val e = engine(hardcore = true)
        val text = "写".repeat(100)
        assertTrue(e.onTextChanged(text, 0))
        assertFalse(e.onTextChanged(text.take(60), 100))
        assertTrue(e.onTextChanged(text.take(80), 200))
    }

    @Test
    fun hardcoreCannotBeDeletedWordByWord() {
        val e = engine(hardcore = true)
        assertTrue(e.onTextChanged("one two th", 0))
        assertTrue(e.onTextChanged("one two", 100))
        assertFalse(e.onTextChanged("one tw", 200))
    }
}
