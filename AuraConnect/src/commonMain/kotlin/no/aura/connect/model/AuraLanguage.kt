package no.aura.connect.model

/**
 * Canonical 15-language catalog shared across every Aura app (`AuraAmp`, `AuraBox`, `AuraRemote`, `AuraCore`).
 * English (`en`) is always the default source language.
 */
enum class AuraLanguage(
    val code: String,
    val nativeName: String,
    val localeTag: String,
) {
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
        val DEFAULT: AuraLanguage = EN

        fun fromCode(raw: String?): AuraLanguage {
            val normalized = raw?.trim()?.lowercase()?.substringBefore('-')?.substringBefore('_') ?: return DEFAULT
            if (normalized in setOf("no", "nb", "nn")) return NB
            return entries.firstOrNull { it.code == normalized } ?: DEFAULT
        }
    }
}
