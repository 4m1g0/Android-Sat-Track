package org.lizardapps.sat.core

/** The pages of TinyGS go by its own names of the satellites; its public list of elements says which number each one has. */
object TinygsParser {
    const val LIST = "https://api.tinygs.com/v1/tinygs_supported.txt"
    private const val PAGE = "https://app.tinygs.com/satellite/"

    /** The list has the names that are shown; these have another one in the address. */
    private val renamed = mapOf("Norby" to "Norbi")

    /** Address of the page by NORAD number. A satellite can be more than once, with each transmitter: the first is the main one. */
    fun pages(text: String): Map<Int, String> {
        val lines = text.removePrefix("\uFEFF").lines().map { it.trimEnd() }.filter { it.isNotBlank() }
        val pages = LinkedHashMap<Int, String>()
        for (i in 0 until lines.size - 2) {
            val (name, one, two) = lines.subList(i, i + 3)
            if (!one.startsWith("1 ") || !two.startsWith("2 ") || one.length < 60) continue
            val number = runCatching { catalogNumber(one.substring(2, 7), i + 2) }.getOrNull() ?: continue
            if (number !in pages) pages[number] = page(name.replace(Regex(""" \(\d+ TX\)$"""), "").trim())
        }
        return pages
    }

    /** The same from lines "number name". */
    fun names(text: String): Map<Int, String> = text.lines().mapNotNull { line ->
        line.substringBefore(' ').toIntOrNull()?.let { it to page(line.substringAfter(' ').trim()) }
    }.toMap()

    private fun page(shown: String) = PAGE + java.net.URLEncoder.encode(renamed[shown] ?: shown, "UTF-8").replace("+", "%20")
}
