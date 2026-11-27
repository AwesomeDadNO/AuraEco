import AuthenticationServices
import AVFoundation
import Foundation
import MobileVLCKit
import Security
import UIKit
import AuraBoxIpad

/// The iPad's native services for the Kotlin side (see NativeBridge.kt): Keychain, VLCKit players and web sign-in.
final class AppBridge: NSObject, NativeBridge, ASWebAuthenticationPresentationContextProviding {
    static let shared = AppBridge()
    private var authSession: ASWebAuthenticationSession?

    override init() {
        super.init()
        // Music keeps playing with the screen locked or in another app (UIBackgroundModes: audio).
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .moviePlayback)
        try? AVAudioSession.sharedInstance().setActive(true)
    }

    // MARK: Keychain (generic passwords, this device only). Values are never logged.

    private func query(_ service: String, _ key: String) -> [String: Any] {
        [kSecClass as String: kSecClassGenericPassword,
         kSecAttrService as String: service,
         kSecAttrAccount as String: key]
    }

    func keychainGet(service: String, key: String) -> String? {
        var q = query(service, key)
        q[kSecReturnData as String] = true
        q[kSecMatchLimit as String] = kSecMatchLimitOne
        var out: CFTypeRef?
        guard SecItemCopyMatching(q as CFDictionary, &out) == errSecSuccess, let data = out as? Data else { return nil }
        return String(data: data, encoding: .utf8)
    }

    func keychainSet(service: String, key: String, value: String) -> Bool {
        let data = Data(value.utf8)
        let q = query(service, key)
        let attrs: [String: Any] = [kSecValueData as String: data,
                                    kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly]
        let status = SecItemUpdate(q as CFDictionary, attrs as CFDictionary)
        if status == errSecSuccess { return true }
        if status != errSecItemNotFound { return false }
        var add = q
        add.merge(attrs) { _, new in new }
        return SecItemAdd(add as CFDictionary, nil) == errSecSuccess
    }

    func keychainRemove(service: String, key: String) {
        SecItemDelete(query(service, key) as CFDictionary)
    }

    // MARK: Players

    func createPlayer() -> any NativePlayer { VlcPlayer() }

    func keepScreenOn(on: Bool) {
        DispatchQueue.main.async { UIApplication.shared.isIdleTimerDisabled = on }
    }

    // MARK: Web sign-in (Spotify)

    func webAuthenticate(url: String, callbackScheme: String, completion: @escaping (String?) -> Void) {
        guard let u = URL(string: url) else { completion(nil); return }
        let session = ASWebAuthenticationSession(url: u, callbackURLScheme: callbackScheme) { [weak self] back, _ in
            self?.authSession = nil
            completion(back?.absoluteString)
        }
        session.presentationContextProvider = self
        session.prefersEphemeralWebBrowserSession = false
        authSession = session
        if !session.start() { authSession = nil; completion(nil) }
    }

    func presentationAnchor(for session: ASWebAuthenticationSession) -> ASPresentationAnchor {
        UIApplication.shared.connectedScenes.compactMap { ($0 as? UIWindowScene)?.keyWindow }.first ?? ASPresentationAnchor()
    }
}

/// One MobileVLCKit player. VLCKit calls the delegate on the main thread.
final class VlcPlayer: NSObject, NativePlayer, VLCMediaPlayerDelegate {
    private let player = VLCMediaPlayer()
    private let view: UIView = {
        let v = UIView()
        v.backgroundColor = .black
        v.isUserInteractionEnabled = false
        return v
    }()
    private weak var listenerRef: AnyObject?
    private var listener: (any NativePlayerListener)?
    private var wasPlaying = false

    override init() {
        super.init()
        player.delegate = self
        player.drawable = view
    }

    func load(url: String) {
        guard let u = URL(string: url) else { listener?.error(); return }
        let media = VLCMedia(url: u)
        media.addOption(":network-caching=1500")
        player.media = media
    }

    func play() { player.play() }
    func pause() { if player.isPlaying { player.pause() } }
    func stop() { player.stop() }
    func seekTo(ms: Int64) { player.time = VLCTime(int: Int32(clamping: ms)) }
    func setVolume(value: Float) { player.audio?.volume = Int32(max(0, min(1, value)) * 100) }
    func positionMs() -> Int64 { Int64(player.time.intValue) }
    func durationMs() -> Int64 { Int64(player.media?.length.intValue ?? 0) }
    func seekable() -> Bool { player.isSeekable }
    func playing() -> Bool { player.isPlaying }

    private func tracks(_ ids: [Any]?, _ names: [Any]?) -> [NativeTrack] {
        let i = (ids ?? []).compactMap { ($0 as? NSNumber)?.int32Value }
        let n = (names ?? []).map { "\($0)" }
        return zip(i, n).map { NativeTrack(id: $0.0, name: $0.1) }
    }

    func audioTracks() -> [NativeTrack] { tracks(player.audioTrackIndexes, player.audioTrackNames).filter { $0.id >= 0 } }
    func currentAudioTrack() -> Int32 { player.currentAudioTrackIndex }
    func selectAudioTrack(id: Int32) { player.currentAudioTrackIndex = id }
    func subtitleTracks() -> [NativeTrack] { tracks(player.videoSubTitlesIndexes, player.videoSubTitlesNames).filter { $0.id >= 0 } }
    func currentSubtitleTrack() -> Int32 { player.currentVideoSubTitleIndex }
    func selectSubtitleTrack(id: Int32) { player.currentVideoSubTitleIndex = id }
    func videoView() -> UIView { view }

    func setListener(listener: (any NativePlayerListener)?) { self.listener = listener }

    func dispose() {
        player.delegate = nil
        player.stop()
        listener = nil
    }

    func mediaPlayerStateChanged(_ aNotification: Notification) {
        switch player.state {
        case .playing:
            if !wasPlaying { wasPlaying = true; listener?.playingChanged(playing: true) }
        case .paused, .stopped:
            if wasPlaying { wasPlaying = false; listener?.playingChanged(playing: false) }
        case .ended:
            wasPlaying = false
            listener?.ended()
        case .error:
            wasPlaying = false
            listener?.error()
        default:
            break
        }
    }
}
