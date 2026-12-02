package com.aura.amp.data

import android.content.Context
import android.content.SharedPreferences

object UserPreferences {
    private const val PREF_NAME = "aura_user_prefs"
    private const val KEY_USERNAME = "user_name"
    private const val KEY_AVATAR = "user_avatar"
    private const val KEY_FIRST_LAUNCH = "is_first_launch"
    private const val KEY_WELCOME_VERSION = "amp_welcome_version"
    private const val CURRENT_WELCOME_VERSION = 2
    private const val KEY_WELCOME_LAST_SHOWN_AT = "amp_welcome_last_shown_at"
    private const val KEY_DAILY_QUOTE = "amp_daily_quote"
    private const val KEY_DAILY_QUOTE_AUTHOR = "amp_daily_quote_author"
    private const val KEY_DAILY_QUOTE_FETCHED_AT = "amp_daily_quote_fetched_at"
    private const val DAY_MS = 24L * 60L * 60L * 1000L

    private const val KEY_DEEZER_ARL = "deezer_arl_token"
    private const val KEY_PLEX_TOKEN = "plex_auth_token"
    private const val KEY_PLEX_USER = "plex_user_name"
    private const val KEY_EMBY_URL = "emby_server_url"
    private const val KEY_EMBY_TOKEN = "emby_access_token"
    private const val KEY_EMBY_USER_ID = "emby_user_id"
    private const val KEY_EMBY_USER_NAME = "emby_user_name"
    private const val KEY_JELLYFIN_URL = "jellyfin_server_url"
    private const val KEY_JELLYFIN_TOKEN = "jellyfin_access_token"
    private const val KEY_JELLYFIN_USER_ID = "jellyfin_user_id"
    private const val KEY_JELLYFIN_USER_NAME = "jellyfin_user_name"

    private const val KEY_AMC_URL = "amc_server_url"
    private const val KEY_AMC_TOKEN = "amc_access_token"
    private const val KEY_AMC_SERVER_ID = "amc_server_id"
    private const val KEY_AMC_SERVER_NAME = "amc_server_name"

    private fun prefs(context: Context): SharedPreferences {
        return context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    }

    fun getUserName(context: Context): String {
        return prefs(context).getString(KEY_USERNAME, "") ?: ""
    }

    fun setUserName(context: Context, name: String) {
        prefs(context).edit().putString(KEY_USERNAME, name).apply()
    }

    fun getUserAvatar(context: Context): String {
        return prefs(context).getString(KEY_AVATAR, "🎧") ?: "🎧"
    }

    fun setUserAvatar(context: Context, avatar: String) {
        prefs(context).edit().putString(KEY_AVATAR, avatar).apply()
    }

    fun isFirstLaunch(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_FIRST_LAUNCH, true)
    }

    fun setFirstLaunchCompleted(context: Context) {
        prefs(context).edit().putBoolean(KEY_FIRST_LAUNCH, false).apply()
    }

    fun shouldShowWelcome(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean {
        val stored = prefs(context)
        val firstWelcomeNeeded = stored.getInt(KEY_WELCOME_VERSION, 0) < CURRENT_WELCOME_VERSION
        val lastShown = stored.getLong(KEY_WELCOME_LAST_SHOWN_AT, 0L)
        return firstWelcomeNeeded || lastShown == 0L || nowMs - lastShown >= DAY_MS
    }

    fun setWelcomeSeen(context: Context) {
        prefs(context).edit()
            .putInt(KEY_WELCOME_VERSION, CURRENT_WELCOME_VERSION)
            .putLong(KEY_WELCOME_LAST_SHOWN_AT, System.currentTimeMillis())
            .apply()
    }

    data class DailyQuote(val text: String, val author: String, val fetchedAtMs: Long)

    fun getDailyQuote(context: Context): DailyQuote? {
        val stored = prefs(context)
        val text = stored.getString(KEY_DAILY_QUOTE, "").orEmpty()
        if (text.isBlank()) return null
        return DailyQuote(
            text = text,
            author = stored.getString(KEY_DAILY_QUOTE_AUTHOR, "").orEmpty(),
            fetchedAtMs = stored.getLong(KEY_DAILY_QUOTE_FETCHED_AT, 0L),
        )
    }

    fun isDailyQuoteFresh(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean {
        val fetchedAt = prefs(context).getLong(KEY_DAILY_QUOTE_FETCHED_AT, 0L)
        return fetchedAt > 0L && nowMs - fetchedAt < DAY_MS
    }

    fun saveDailyQuote(context: Context, text: String, author: String, nowMs: Long = System.currentTimeMillis()) {
        if (text.isBlank()) return
        prefs(context).edit()
            .putString(KEY_DAILY_QUOTE, text.take(2000))
            .putString(KEY_DAILY_QUOTE_AUTHOR, author.take(256))
            .putLong(KEY_DAILY_QUOTE_FETCHED_AT, nowMs)
            .apply()
    }

    // Eclipse Deezer ARL Token
    fun getDeezerArlToken(context: Context): String {
        return prefs(context).getString(KEY_DEEZER_ARL, "") ?: ""
    }

    fun setDeezerArlToken(context: Context, token: String) {
        prefs(context).edit().putString(KEY_DEEZER_ARL, token).apply()
    }

    fun getEclipseManifestUrl(context: Context): String {
        val token = getDeezerArlToken(context)
        if (token.isBlank()) return ""
        return "https://eclipse.ultramax.vip/$token/manifest.json"
    }

    // Plex Auth Credentials
    fun getPlexAuthToken(context: Context): String {
        return prefs(context).getString(KEY_PLEX_TOKEN, "") ?: ""
    }

    fun setPlexAuthToken(context: Context, token: String) {
        prefs(context).edit().putString(KEY_PLEX_TOKEN, token).apply()
    }

    fun getPlexUserName(context: Context): String {
        return prefs(context).getString(KEY_PLEX_USER, "") ?: ""
    }

    fun setPlexUserName(context: Context, name: String) {
        prefs(context).edit().putString(KEY_PLEX_USER, name).apply()
    }

    // Emby connection state. Passwords are never persisted; the server-issued token is used after login.
    fun getEmbyServerUrl(context: Context) = prefs(context).getString(KEY_EMBY_URL, "").orEmpty()
    fun getEmbyAccessToken(context: Context) = prefs(context).getString(KEY_EMBY_TOKEN, "").orEmpty()
    fun getEmbyUserId(context: Context) = prefs(context).getString(KEY_EMBY_USER_ID, "").orEmpty()
    fun getEmbyUserName(context: Context) = prefs(context).getString(KEY_EMBY_USER_NAME, "").orEmpty()
    fun isEmbyConnected(context: Context) = getEmbyServerUrl(context).isNotBlank() && getEmbyAccessToken(context).isNotBlank()
    fun saveEmbyConnection(context: Context, url: String, token: String, userId: String, userName: String) {
        prefs(context).edit().putString(KEY_EMBY_URL, url.trim().trimEnd('/'))
            .putString(KEY_EMBY_TOKEN, token).putString(KEY_EMBY_USER_ID, userId).putString(KEY_EMBY_USER_NAME, userName).apply()
    }
    fun clearEmbyConnection(context: Context) {
        prefs(context).edit().remove(KEY_EMBY_URL).remove(KEY_EMBY_TOKEN).remove(KEY_EMBY_USER_ID).remove(KEY_EMBY_USER_NAME).apply()
    }

    // Jellyfin has separate connection state and never shares Emby or Plex credentials.
    fun getJellyfinServerUrl(context: Context) = prefs(context).getString(KEY_JELLYFIN_URL, "").orEmpty()
    fun getJellyfinAccessToken(context: Context) = prefs(context).getString(KEY_JELLYFIN_TOKEN, "").orEmpty()
    fun getJellyfinUserId(context: Context) = prefs(context).getString(KEY_JELLYFIN_USER_ID, "").orEmpty()
    fun getJellyfinUserName(context: Context) = prefs(context).getString(KEY_JELLYFIN_USER_NAME, "").orEmpty()
    fun isJellyfinConnected(context: Context) = getJellyfinServerUrl(context).isNotBlank() && getJellyfinAccessToken(context).isNotBlank()
    fun saveJellyfinConnection(context: Context, url: String, token: String, userId: String, userName: String) {
        prefs(context).edit().putString(KEY_JELLYFIN_URL, url.trim().trimEnd('/'))
            .putString(KEY_JELLYFIN_TOKEN, token).putString(KEY_JELLYFIN_USER_ID, userId).putString(KEY_JELLYFIN_USER_NAME, userName).apply()
    }
    fun clearJellyfinConnection(context: Context) {
        prefs(context).edit().remove(KEY_JELLYFIN_URL).remove(KEY_JELLYFIN_TOKEN).remove(KEY_JELLYFIN_USER_ID).remove(KEY_JELLYFIN_USER_NAME).apply()
    }

    // AuraCore & AuraMusic Companion (AMC) connection state
    private const val KEY_AURACORE_VERSION = "auracore_version"

    private const val KEY_AURACORE_PLAIN_URL = "auracore_plain_url"
    private const val KEY_AURACORE_PIN = "auracore_tls_pin"

    /** Where calls to AuraCore go: its encrypted address once paired with its key, else the plain one. */
    fun getAuraCoreServerUrl(context: Context) = prefs(context).getString(KEY_AMC_URL, "").orEmpty()
        .also { com.aura.amp.repository.AuraCoreTls.load(context) }
    /** AuraCore's plain home-network address (music and cover links); empty when calls also go there. */
    fun getAuraCorePlainUrl(context: Context) = prefs(context).getString(KEY_AURACORE_PLAIN_URL, "").orEmpty()
    /** AuraCore's key (base64 SHA-256 of its public key), remembered at pairing. */
    fun getAuraCorePin(context: Context) = prefs(context).getString(KEY_AURACORE_PIN, "").orEmpty()
    fun setAuraCoreEncrypted(context: Context, url: String, plainUrl: String, pin: String) {
        prefs(context).edit().putString(KEY_AMC_URL, url.trim().trimEnd('/'))
            .putString(KEY_AURACORE_PLAIN_URL, plainUrl.trim().trimEnd('/')).putString(KEY_AURACORE_PIN, pin).apply()
    }
    fun getAuraCoreAccessToken(context: Context) = prefs(context).getString(KEY_AMC_TOKEN, "").orEmpty()
    fun getAuraCoreServerId(context: Context) = prefs(context).getString(KEY_AMC_SERVER_ID, "").orEmpty()
    fun getAuraCoreServerName(context: Context) = prefs(context).getString(KEY_AMC_SERVER_NAME, "").orEmpty()
    fun getAuraCoreVersion(context: Context) = prefs(context).getString(KEY_AURACORE_VERSION, "1.0.7-alpha").orEmpty()
    fun isAuraCoreConnected(context: Context) = getAuraCoreServerUrl(context).isNotBlank() && getAuraCoreAccessToken(context).isNotBlank()

    fun saveAuraCoreConnection(
        context: Context,
        url: String,
        token: String,
        serverId: String,
        serverName: String,
        version: String = "1.0.7-alpha",
        plainUrl: String? = null,
        pin: String? = null,
    ) {
        prefs(context).edit()
            .putString(KEY_AMC_URL, url.trim().trimEnd('/'))
            .apply { if (pin != null && plainUrl != null) putString(KEY_AURACORE_PLAIN_URL, plainUrl.trim().trimEnd('/')).putString(KEY_AURACORE_PIN, pin)
                     else remove(KEY_AURACORE_PLAIN_URL).remove(KEY_AURACORE_PIN) }
            .putString(KEY_AMC_TOKEN, token)
            .putString(KEY_AMC_SERVER_ID, serverId)
            .putString(KEY_AMC_SERVER_NAME, serverName)
            .putString(KEY_AURACORE_VERSION, version)
            .apply()
    }

    fun clearAuraCoreConnection(context: Context) {
        prefs(context).edit()
            .remove(KEY_AMC_URL)
            .remove(KEY_AURACORE_PLAIN_URL)
            .remove(KEY_AURACORE_PIN)
            .remove(KEY_AMC_TOKEN)
            .remove(KEY_AMC_SERVER_ID)
            .remove(KEY_AMC_SERVER_NAME)
            .remove(KEY_AURACORE_VERSION)
            .apply()
    }

    // AuraMusic Companion (AMC) aliases for full backward compatibility
    fun getAmcServerUrl(context: Context) = getAuraCoreServerUrl(context)
    fun getAmcAccessToken(context: Context) = getAuraCoreAccessToken(context)
    fun getAmcServerId(context: Context) = getAuraCoreServerId(context)
    fun getAmcServerName(context: Context) = getAuraCoreServerName(context)
    fun isAmcConnected(context: Context) = isAuraCoreConnected(context)
    fun saveAmcConnection(context: Context, url: String, token: String, serverId: String, serverName: String) =
        saveAuraCoreConnection(context, url, token, serverId, serverName)
    fun clearAmcConnection(context: Context) = clearAuraCoreConnection(context)
}
