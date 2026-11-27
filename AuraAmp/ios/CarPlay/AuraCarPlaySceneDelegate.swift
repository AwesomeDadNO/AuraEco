import CarPlay
import Foundation

/// Driver-safe CarPlay browsing for the future Aura Amp iOS app.
///
/// IMPORTANT: This file is not attached to an Xcode target yet. The real iOS
/// audio engine must implement AuraCarPlayMusicLibrary and register it before
/// CarPlay connects. CarPlay requires Apple's approved audio entitlement.
@available(iOS 14.0, *)
struct AuraCarPlayTrack: Identifiable {
    let id: String
    let title: String
    let artist: String
}

@available(iOS 14.0, *)
struct AuraCarPlayPlaylist {
    let id: String
    let title: String
    let tracks: [AuraCarPlayTrack]
}

@available(iOS 14.0, *)
protocol AuraCarPlayMusicLibrary: AnyObject {
    func availablePlaylists() -> [AuraCarPlayPlaylist]
    func availableOfflineTracks() -> [AuraCarPlayTrack]
    func play(_ track: AuraCarPlayTrack)
}

/// Assign from the real iOS app on startup. No sample tracks or fake playback.
@available(iOS 14.0, *)
enum AuraCarPlayIntegration {
    static weak var library: (any AuraCarPlayMusicLibrary)?
}

@available(iOS 14.0, *)
final class AuraCarPlaySceneDelegate: UIResponder, CPTemplateApplicationSceneDelegate {
    private weak var controller: CPInterfaceController?

    func templateApplicationScene(_ templateApplicationScene: CPTemplateApplicationScene,
                                  didConnect interfaceController: CPInterfaceController) {
        controller = interfaceController
        showRoot()
    }

    func templateApplicationScene(_ templateApplicationScene: CPTemplateApplicationScene,
                                  didDisconnect interfaceController: CPInterfaceController) {
        controller = nil
    }

    private func showRoot() {
        let offline = CPListItem(text: "Offline downloads", detailText: "Music available without internet")
        offline.handler = { [weak self] _, completion in
            let tracks = AuraCarPlayIntegration.library?.availableOfflineTracks() ?? []
            self?.showTracks(tracks, title: "Offline downloads")
            completion()
        }
        let playlists = (AuraCarPlayIntegration.library?.availablePlaylists() ?? []).map { playlist in
            let item = CPListItem(text: playlist.title, detailText: "\(playlist.tracks.count) songs")
            item.handler = { [weak self] _, completion in
                self?.showTracks(playlist.tracks, title: playlist.title)
                completion()
            }
            return item
        }
        let sections = [
            CPListSection(items: [offline], header: "Library", sectionIndexTitle: nil),
            CPListSection(items: playlists, header: "Playlists", sectionIndexTitle: nil)
        ]
        let root = CPListTemplate(title: "AURA AMP", sections: sections)
        controller?.setRootTemplate(root, animated: false, completion: nil)
    }

    private func showTracks(_ tracks: [AuraCarPlayTrack], title: String) {
        let items: [CPListItem] = tracks.map { track in
            let item = CPListItem(text: track.title, detailText: track.artist)
            item.handler = { _, completion in
                AuraCarPlayIntegration.library?.play(track)
                completion()
            }
            return item
        }
        let template = CPListTemplate(title: title,
            sections: [CPListSection(items: items)])
        controller?.pushTemplate(template, animated: true, completion: nil)
    }
}
