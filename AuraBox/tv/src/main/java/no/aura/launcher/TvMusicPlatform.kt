package no.aura.launcher

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import no.aura.box.AuraPlatform
import no.aura.box.Device
import no.aura.box.I18n
import no.aura.box.Language
import no.aura.box.KeyValueStore
import no.aura.box.LocalPlatform
import no.aura.box.androidTvMusicRuntime

internal class TvMusicPlatform(context: Context) : AuraPlatform {
    override val device = Device.TV
    override val auraAmp = no.aura.box.AndroidAuraAmpCompanion(context, forTv = true)
    override val hasMouse = false
    override val notAvailable = emptyList<String>()
    private var activeProfile = "main"
    private val preferences = context.getSharedPreferences("aura_shared_tv", Context.MODE_PRIVATE)
    private val secure = no.aura.cortex.AndroidKeystoreStorage(context, "aura_shared_tv")
    override val extensions = androidTvMusicRuntime(context)
    override val store: KeyValueStore = object : KeyValueStore {
        override fun get(key: String) = preferences.getString(if (key == "weather.city") weatherCityKey(activeProfile) else key, null)
        override fun put(key: String, value: String?) {
            preferences.edit().putString(if (key == "weather.city") weatherCityKey(activeProfile) else key, value).apply()
        }
        override fun getSecret(key: String): String? = secure.get(key)
        override fun putSecret(key: String, value: String?) {
            if (value == null) secure.remove(key) else secure.put(key, value)
        }
    }

    init { I18n.language = store.get("language")?.let(Language::fromCode) ?: Language.EN }

    fun setLanguage(language: Language, profileId: String = "main") {
        store.put(languageKey(profileId), language.code)
        I18n.language = language
    }

    fun loadLanguage(profileId: String) {
        activeProfile = profileId
        I18n.language = Language.fromCode(store.get(languageKey(profileId)) ?: store.get("language").orEmpty())
    }

    private fun weatherCityKey(profileId: String) = if (profileId == "main") "weather.city" else "profile.$profileId.weather.city"

    private fun languageKey(profileId: String) = if (profileId == "main") "language" else "profile.$profileId.language"

    override fun genreFont(typeface: String, bold: Boolean, italic: Boolean) = FontFamily.Default
}
