# AURA AMP — iOS WidgetKit preparation

This folder is a **source scaffold**, not a shipped iOS widget. The repository does not yet contain an iOS application Xcode project or a Widget Extension target.

To activate:
1. Create the native iOS app target and a WidgetKit Extension target in Xcode (iOS 17+ recommended); include `AuraAmpWidget.swift` in the extension and register its Widget in the extension bundle's widget entry point.
2. Enable the same **App Groups** entitlement for both targets; replace `group.com.aura.amp` with the actual provisioned App Group ID.
3. Register the `auraamp://player` URL scheme in the host app, with an appropriate open-player route.
4. On media transitions and play/pause state changes, persist `widget.title`, `widget.artist`, and `widget.playing` in the shared App Group defaults, then invoke `WidgetCenter.shared.reloadTimelines(ofKind: "AuraAmpWidget")`.
5. To support actual play/pause and next-song controls inside the widget, add **AudioPlaybackIntent** implementations in the iOS audio app, not URL-only buttons. Do not present a passive glyph as a functioning playback control.

Android widget already supports album artwork, play/pause, next, previous, app opening and theme switching. The iOS scaffold shares its brand style but cannot share Android RemoteViews code.
