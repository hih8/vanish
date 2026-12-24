package com.vanish.writer

import java.text.Collator

/** UNLOCKED means the folder has a password, but is open right now. */
enum class Protection { NONE, LOCKED, UNLOCKED }

data class Folder(val id: Long, val name: String, val protection: Protection = Protection.NONE)

/** A null [folderId] means the top level. Ids are creation times in milliseconds. */
data class Draft(
    val id: Long,
    val text: String,
    val name: String,
    val folderId: Long? = null,
    val modifiedAt: Long = id,
)

/** NEWEST and OLDEST sort by creation time. The names are saved in preferences, so keep them. */
enum class SortOrder { NAME_ASC, NAME_DESC, NEWEST, OLDEST }

data class Library(val folders: List<Folder> = emptyList(), val drafts: List<Draft> = emptyList()) {
    fun sortedFolders(order: SortOrder): List<Folder> =
        folders.sortedWith(comparator(order, { it.name }, { it.id }))

    fun draftsIn(folderId: Long?, order: SortOrder): List<Draft> =
        drafts.filter { it.folderId == folderId }
            .sortedWith(comparator(order, { it.name }, { it.id }))
}

private fun <T> comparator(
    order: SortOrder,
    name: (T) -> String,
    id: (T) -> Long,
): Comparator<T> {
    val byName = Comparator<T> { a, b -> compareNatural(name(a), name(b)) }.thenBy(id)
    return when (order) {
        SortOrder.NAME_ASC -> byName
        SortOrder.NAME_DESC -> byName.reversed()
        SortOrder.NEWEST -> compareByDescending(id)
        SortOrder.OLDEST -> compareBy(id)
    }
}

private val CHUNKS = Regex("\\d+|\\D+")

/** Compares names by the current language's alphabet, with "Dec 9" before "Dec 14". */
fun compareNatural(a: String, b: String): Int {
    val collator = Collator.getInstance()
    val left = CHUNKS.findAll(a).map { it.value }.toList()
    val right = CHUNKS.findAll(b).map { it.value }.toList()
    for ((x, y) in left.zip(right)) {
        val bothNumbers = x[0].isDigit() && y[0].isDigit()
        val result = if (bothNumbers) x.toBigInteger().compareTo(y.toBigInteger()) else collator.compare(x, y)
        if (result != 0) {
            return result
        }
    }
    return left.size.compareTo(right.size)
}

private const val TITLE_WORDS = 4
private const val TITLE_CHARS = 30
private val SENTENCE_END = Regex("[.!?。！？，、](?=\\s|$)|[。！？，、]")

/** Names a draft after the first few words of its first sentence. Empty if there are none. */
fun draftTitle(text: String): String {
    val sentence = text.lineSequence()
        .flatMap { it.split(SENTENCE_END) }
        .map { it.trim(::isTitleEdge) }
        .firstOrNull { it.isNotEmpty() } ?: return ""
    val words = sentence.split(Regex("\\s+")).take(TITLE_WORDS)
    var title = words.first()
    for (word in words.drop(1)) {
        if (title.length + 1 + word.length > TITLE_CHARS) {
            break
        }
        title += " $word"
    }
    if (title.length > TITLE_CHARS) {
        // Never cut an emoji in half.
        val end = if (title[TITLE_CHARS - 1].isHighSurrogate()) TITLE_CHARS - 1 else TITLE_CHARS
        title = title.substring(0, end)
    }
    return title.trim(::isTitleEdge)
}

/** Spaces and punctuation. Vowel signs, as in Hindi or Thai, are part of the word and stay. */
private fun isTitleEdge(char: Char): Boolean = char.isWhitespace() || when (char.category) {
    CharCategory.DASH_PUNCTUATION, CharCategory.START_PUNCTUATION, CharCategory.END_PUNCTUATION,
    CharCategory.CONNECTOR_PUNCTUATION, CharCategory.OTHER_PUNCTUATION,
    CharCategory.INITIAL_QUOTE_PUNCTUATION, CharCategory.FINAL_QUOTE_PUNCTUATION,
    -> true
    else -> false
}
