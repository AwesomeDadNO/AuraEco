package com.aura.amp.i18n

import java.util.Locale

/**
 * AuraAmp's translations. The app is written in English; [tr] gives the text in the phone's language when there is a
 * translation (the same 14 languages as AuraBox), and the English text otherwise. Placeholders are `%s`, or
 * `%1$s`, `%2$s` where a language puts them in another order.
 */
object I18n {
    /** The languages translated, in the order of every row in the tables. */
    val LANGUAGES = listOf("nb", "de", "fr", "es", "pt", "nl", "da", "sv", "pl", "ru", "uk", "ja", "ko", "zh")

    /** The language in use; follows the phone's language unless set. */
    @Volatile var language: String = fromLocale(Locale.getDefault())

    fun fromLocale(locale: Locale): String = when (val code = locale.language.lowercase(Locale.ROOT)) {
        "no", "nb", "nn" -> "nb"
        else -> code
    }

    internal val tables: Map<String, Array<String>> by lazy {
        val all = HashMap<String, Array<String>>()
        listOf(I18nPart1, I18nPart2, I18nPart3, I18nPart4, I18nPart5, I18nPart6).forEach { all.putAll(it) }
        all
    }

    fun text(english: String): String {
        val index = LANGUAGES.indexOf(language)
        if (index < 0) return english
        return tables[english]?.getOrNull(index)?.takeIf { it.isNotBlank() } ?: english
    }
}

/** [english] in the app's language, with [args] put in its placeholders. */
fun tr(english: String, vararg args: Any?): String {
    val text = I18n.text(english)
    if (args.isEmpty()) return text
    return runCatching { String.format(Locale.getDefault(), text, *args) }
        .getOrElse { String.format(Locale.ROOT, english, *args) }
}

/** One table row: the translations in [I18n.LANGUAGES] order (the unit test checks that every row has all 14). */
internal fun r(vararg texts: String): Array<String> = arrayOf(*texts)

/** A two-colour heading ("Your" + "Library"): the translated phrase split after its first word. Languages without
 *  spaces get it all in the accent colour. */
fun twoTone(english: String): Pair<String, String> {
    val text = I18n.text(english)
    val space = text.indexOf(' ')
    return if (space < 0) "" to text else text.substring(0, space + 1) to text.substring(space + 1)
}
