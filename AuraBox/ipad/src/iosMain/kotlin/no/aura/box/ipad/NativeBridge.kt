package no.aura.box.ipad

import platform.UIKit.UIView

/**
 * The iPad app's native Keychain and video services (implemented in iosApp/iosApp/NativeBridge.swift).
 */
interface NativeBridge {
    /** The Keychain (kSecClassGenericPassword, this device only, after first unlock). Values are never logged. */
    fun keychainGet(service: String, key: String): String?
    fun keychainSet(service: String, key: String, value: String): Boolean
    fun keychainRemove(service: String, key: String)
    fun createPlayer(): NativePlayer
    /** Keeps the screen awake and activates the app's audio session while a video is open. */
    fun setVideoMode(active: Boolean)
}

/** One VLCKit media player (MobileVLCKit). Times are milliseconds; track ids are VLC's (-1 = off). */
interface NativePlayer {
    fun load(url: String)
    fun play()
    fun pause()
    fun seekTo(ms: Long)
    fun positionMs(): Long
    fun durationMs(): Long
    fun playing(): Boolean
    fun audioTracks(): List<NativeTrack>
    fun currentAudioTrack(): Int
    fun selectAudioTrack(id: Int)
    fun subtitleTracks(): List<NativeTrack>
    fun currentSubtitleTrack(): Int
    fun selectSubtitleTrack(id: Int)
    /** The view VLC draws video into. */
    fun videoView(): UIView
    fun setListener(listener: NativePlayerListener?)
    /** Stops and frees the player (named so it cannot clash with Objective-C's release). */
    fun dispose()
}

interface NativePlayerListener {
    fun playingChanged(playing: Boolean)
    fun ended()
    fun error()
}

class NativeTrack(val id: Int, val name: String)
