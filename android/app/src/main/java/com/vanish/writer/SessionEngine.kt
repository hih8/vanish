package com.vanish.writer

import java.text.BreakIterator
import java.util.Locale

sealed interface Goal {
    data class Time(val minutes: Int) : Goal
    data class Words(val count: Int) : Goal
}

data class SessionConfig(val goal: Goal, val hardcore: Boolean)

enum class Status { WAITING, WRITING, COMPLETED, ERASED }

/**
 * Pure session rules, free of Android types. All times are in milliseconds from
 * one monotonic clock. The session starts with the first keystroke.
 */
class SessionEngine(val config: SessionConfig) {
    var status = Status.WAITING
        private set
    var text = ""
        private set
    var elapsedMs = 0L
        private set

    /** Finished words in hardcore mode. It only grows, so nobody can delete back word by word. */
    private var locked = ""
    private var startedAt = 0L
    private var lastInputAt = 0L

    var wordCount = 0
        private set

    /** Applies an edit. Returns false when the edit is refused. */
    fun onTextChanged(newText: String, now: Long): Boolean {
        tick(now)
        if (status == Status.ERASED) {
            return false
        }
        if (status == Status.COMPLETED) {
            setText(newText)
            return true
        }
        if (config.hardcore && !newText.startsWith(locked)) {
            return false
        }
        if (newText == text) {
            return true
        }
        // Deleting is allowed, but only real input resets the idle clock.
        val typed = !isPureDeletion(text, newText)
        setText(newText)
        if (typed) {
            if (status == Status.WAITING) {
                status = Status.WRITING
                startedAt = now
            }
            lastInputAt = now
        }
        val goal = config.goal
        if (status == Status.WRITING && goal is Goal.Words && wordCount >= goal.count) {
            elapsedMs = now - startedAt
            status = Status.COMPLETED
        }
        return true
    }

    /** Advances the clock. Stays correct if ticks were delayed in the background. */
    fun tick(now: Long) {
        if (status != Status.WRITING) {
            return
        }
        elapsedMs = now - startedAt
        val eraseAt = lastInputAt + ERASE_MS
        val goal = config.goal
        if (goal is Goal.Time) {
            val completeAt = startedAt + goal.minutes * 60_000L
            if (now >= completeAt && completeAt <= eraseAt) {
                elapsedMs = completeAt - startedAt
                status = Status.COMPLETED
                return
            }
        }
        if (now >= eraseAt) {
            setText("")
            status = Status.ERASED
        }
    }

    private fun setText(newText: String) {
        text = newText
        wordCount = countWords(newText)
        val finished = lockedPrefix(newText)
        if (finished.length > locked.length) {
            locked = finished
        }
    }

    /** 0 = safe, 1 = about to be erased. */
    fun danger(now: Long): Float {
        if (status != Status.WRITING) {
            return 0f
        }
        val fading = (now - lastInputAt - WARN_MS).toFloat() / (ERASE_MS - WARN_MS)
        return fading.coerceIn(0f, 1f)
    }

    fun progress(): Float = when (val goal = config.goal) {
        is Goal.Time -> elapsedMs.toFloat() / (goal.minutes * 60_000L)
        is Goal.Words -> wordCount.toFloat() / goal.count
    }.coerceIn(0f, 1f)

    companion object {
        const val WARN_MS = 1_500L
        const val ERASE_MS = 5_000L

        /** Longest unfinished word, or keyboard composition, that stays editable in hardcore mode. */
        private const val OPEN_CHARS = 30

        /**
         * Counts space-separated words. Chinese and Japanese characters count one each,
         * and Thai is split with a dictionary, because these scripts have no spaces.
         */
        fun countWords(text: String): Int {
            var count = 0
            var inWord = false
            var index = 0
            while (index < text.length) {
                val code = text.codePointAt(index)
                val script = Character.UnicodeScript.of(code)
                if (script == Character.UnicodeScript.THAI) {
                    var end = index
                    while (end < text.length && isThai(text[end])) {
                        end++
                    }
                    count += countThaiWords(text.substring(index, end))
                    inWord = false
                    index = end
                    continue
                }
                if (script in CHARACTER_SCRIPTS) {
                    count++
                    inWord = false
                } else if (Character.isWhitespace(code) || isCjkPunctuation(code)) {
                    inWord = false
                } else if (!inWord) {
                    count++
                    inWord = true
                }
                index += Character.charCount(code)
            }
            return count
        }

        private val CHARACTER_SCRIPTS = setOf(
            Character.UnicodeScript.HAN,
            Character.UnicodeScript.HIRAGANA,
            Character.UnicodeScript.KATAKANA,
        )

        private fun isThai(char: Char): Boolean =
            Character.UnicodeScript.of(char.code) == Character.UnicodeScript.THAI

        private fun isCjkPunctuation(code: Int): Boolean =
            code in 0x3000..0x303F || code in 0xFF00..0xFF0F || code in 0xFF1A..0xFF20

        private fun countThaiWords(text: String): Int {
            val words = BreakIterator.getWordInstance(Locale.forLanguageTag("th"))
            words.setText(text)
            var count = 0
            while (words.next() != BreakIterator.DONE) {
                count++
            }
            return count
        }

        /** True if [new] is [old] with one stretch removed and nothing put in its place. */
        private fun isPureDeletion(old: String, new: String): Boolean {
            if (new.length >= old.length) {
                return false
            }
            val prefix = old.commonPrefixWith(new).length
            val suffix = old.commonSuffixWith(new).length
            return prefix + suffix >= new.length
        }

        /** Finished words are locked; the current word stays open for autocorrect. */
        private fun lockedPrefix(text: String): String {
            val wordStart = text.indexOfLast { it.isWhitespace() } + 1
            return text.substring(0, maxOf(wordStart, text.length - OPEN_CHARS)).trimEnd()
        }
    }
}
