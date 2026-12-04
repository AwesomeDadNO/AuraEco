import Foundation

/// One metadata-only snapshot for the AuraAmp widget and the separate AuraBox app.
enum AuraAmpCompanionSnapshot {
    static let appGroup = "group.com.aura.amp.widget"
    static let playerURL = URL(string: "auraamp-companion://player")!
    private static let key = "widget.playback.v1"
    private static let maximumAge: TimeInterval = 3_600

    struct Playback {
        let title: String
        let artist: String
        let playing: Bool
    }

    private static func defaults() -> UserDefaults? {
        guard FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: appGroup) != nil else { return nil }
        return UserDefaults(suiteName: appGroup)
    }

    /// The player calls this when its visible playback state changes. Pass nil when it clears the queue.
    @discardableResult
    static func write(_ playback: Playback?) -> Bool {
        guard let defaults = defaults() else { return false }
        guard let playback else {
            defaults.removeObject(forKey: key)
            return true
        }
        let boundedTitle = bounded(playback.title)
        let boundedArtist = bounded(playback.artist)
        guard !boundedTitle.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            defaults.removeObject(forKey: key)
            return true
        }
        defaults.set([
            "title": boundedTitle,
            "artist": boundedArtist,
            "playing": playback.playing,
            "updatedAt": Date().timeIntervalSince1970,
        ], forKey: key)
        return true
    }

    private static func bounded(_ text: String) -> String {
        let clean = String(String.UnicodeScalarView(text.unicodeScalars.filter {
            $0.properties.generalCategory != .control
        }))
        var length = 0
        return String(clean.prefix { character in
            length += character.utf16.count
            return length <= 160
        })
    }

    static func read() -> Playback? {
        guard let data = defaults()?.dictionary(forKey: key),
              let title = data["title"] as? String, !title.isEmpty, title.utf16.count <= 160,
              let artist = data["artist"] as? String, artist.utf16.count <= 160,
              let playing = data["playing"] as? Bool,
              let updatedAt = data["updatedAt"] as? TimeInterval,
              (-30...maximumAge).contains(Date().timeIntervalSince1970 - updatedAt)
        else { return nil }
        return Playback(title: title, artist: artist, playing: playing)
    }
}
