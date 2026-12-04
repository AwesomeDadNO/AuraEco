# AuraAmp on iOS and iPadOS

AuraAmp has WidgetKit and CarPlay source in this repository. The standalone iOS app target and Widget Extension target still need to be created.

1. Include `AuraAmpCompanionSnapshot.swift` in the AuraAmp app and Widget Extension targets, and include `AuraAmpWidget.swift` in the extension. Register the widget in the extension's entry point. This widget view uses iOS 17 APIs.
2. Provision `group.com.aura.amp.widget` on the same Apple Developer team for the AuraAmp app, Widget Extension and AuraBox iPad targets. Keep the group dedicated to widget metadata. For AuraBox, set `AURA_AMP_APP_GROUP_ENTITLEMENTS = iosApp/AuraAmpWidget.entitlements` when signing with a provisioning profile that allows this group. Builds without the provisioned group can still open the companion app.
3. Register `auraamp-companion` as a URL scheme on the standalone AuraAmp app only. Route the plain `auraamp-companion://player` URL to its player UI. The separate `auraamp` scheme is already used by Spotify sign-in.
4. Call `AuraAmpCompanionSnapshot.write` when the standalone player changes track or state, and pass `nil` when clearing playback. While playing long tracks, refresh the snapshot periodically. Reload `AuraAmpWidget` timelines on changes with WidgetKit. The snapshot contains only the title, artist, playback status and update time. It expires after an hour.
