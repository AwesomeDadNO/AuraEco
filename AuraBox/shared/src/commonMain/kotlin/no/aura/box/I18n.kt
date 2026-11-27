package no.aura.box

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Languages AuraBox speaks. English is the source language; every other language is a table in I18nTables.kt
 * (one row per English text, one column per language). [tmdb] is the language TMDB answers in.
 */
enum class Language(val code: String, val native: String, val tmdb: String) {
    EN("en", "English", "en-US"),
    NB("nb", "Norsk", "nb-NO"),
    DE("de", "Deutsch", "de-DE"),
    FR("fr", "Français", "fr-FR"),
    ES("es", "Español", "es-ES"),
    PT("pt", "Português", "pt-PT"),
    NL("nl", "Nederlands", "nl-NL"),
    DA("da", "Dansk", "da-DK"),
    SV("sv", "Svenska", "sv-SE"),
    PL("pl", "Polski", "pl-PL"),
    RU("ru", "Русский", "ru-RU"),
    UK("uk", "Українська", "uk-UA"),
    JA("ja", "日本語", "ja-JP"),
    KO("ko", "한국어", "ko-KR"),
    ZH("zh", "中文（简体）", "zh-CN"),
    ;
    companion object {
        /** The device's language if AuraBox has it, otherwise English. Norwegian Bokmål/Nynorsk/"no" all map to Norsk. */
        fun fromCode(code: String?): Language {
            val c = code?.lowercase()?.substringBefore('-')?.substringBefore('_') ?: return EN
            if (c in setOf("nb", "nn", "no")) return NB
            return entries.firstOrNull { it.code == c } ?: EN
        }
    }
}

object I18n {
    /** The current language. Reading it inside composition makes text follow a language change at once. */
    var language by mutableStateOf(Language.EN)

    /** Column of [language] in the tables: NB=0 … ZH=13; English has no column. */
    internal fun column(l: Language) = l.ordinal - 1
}

/**
 * The text in the current language. [en] is the English source and the lookup key; `%s` placeholders are filled from
 * [args] in order. Missing translations fall back to English, so nothing is ever blank.
 */
fun t(en: String, vararg args: Any?): String {
    val l = I18n.language
    val text = if (l == Language.EN) en else I18nTables.rows[en]?.getOrNull(I18n.column(l))?.takeIf { it.isNotEmpty() } ?: en
    if (args.isEmpty()) return text
    var i = 0
    return Regex("%s").replace(text) { args.getOrNull(i++)?.toString() ?: "" }
}
