package com.aura.amp.i18n

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every English text the app shows has a translation in all 14 languages, with the same placeholders. */
class I18nTest {
    private val sourceRoot = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }

    /** The `tr("…")` and `twoTone("…")` texts in the source, as Kotlin reads them. */
    private fun textsInSource(): Set<String> {
        val call = Regex("""\b(?:tr|twoTone)\(\s*"((?:[^"\\]|\\.)*)"""")
        return sourceRoot.walkTopDown().filter { it.extension == "kt" && it.parentFile.name != "i18n" }
            .flatMap { file -> call.findAll(file.readText()).map { unescape(it.groupValues[1]) } }
            .toSet()
    }

    private fun unescape(text: String) = buildString {
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '\\' && i + 1 < text.length) {
                append(when (val n = text[i + 1]) { 'n' -> '\n'; 't' -> '\t'; else -> n })
                i += 2
            } else { append(c); i++ }
        }
    }

    private fun placeholders(text: String) =
        Regex("""%(?:\d+\$)?[sd]""").findAll(text).map { it.value }.toList().let { found ->
            if (found.any { it.contains('$') }) found.sorted() else found
        }

    @Test fun everyTextOnScreenIsTranslated() {
        val missing = textsInSource().filter { it !in I18n.tables }
        assertTrue("Not in the translation tables:\n" + missing.joinToString("\n"), missing.isEmpty())
    }

    @Test fun everyRowHasAllLanguages() {
        I18n.tables.forEach { (english, row) ->
            assertEquals("Wrong number of translations for \"$english\"", I18n.LANGUAGES.size, row.size)
            row.forEachIndexed { i, text ->
                assertTrue("Blank ${I18n.LANGUAGES[i]} for \"$english\"", text.isNotBlank())
            }
        }
    }

    @Test fun placeholdersMatch() {
        I18n.tables.forEach { (english, row) ->
            val expected = placeholders(english).map { it.replace(Regex("""\d+\$"""), "") }.sorted()
            row.forEachIndexed { i, text ->
                val got = placeholders(text).map { it.replace(Regex("""\d+\$"""), "") }.sorted()
                assertEquals("Placeholders in ${I18n.LANGUAGES[i]} for \"$english\"", expected, got)
            }
        }
    }

    @Test fun translatedTextIsUsed() {
        val before = I18n.language
        try {
            I18n.language = "nb"
            assertEquals("Ukjent artist", tr("Unknown Artist"))
            assertEquals("Neste på TV-en (1/3)", tr("Up next on the TV (%s/%s)", 1, 3))
            I18n.language = "xx"
            assertEquals("Unknown Artist", tr("Unknown Artist"))
        } finally { I18n.language = before }
    }
}
