# AURA AMP — Apple CarPlay integration handoff

This folder contains a **source-level CarPlay integration adapter**, not a built
or configured iOS app. The repository did not contain an AURA AMP iOS Xcode
project when this work began. Android APKs cannot provide Apple CarPlay apps.

## Required before CarPlay can run
1. Create or connect the AURA AMP iOS application target.
2. Request Apple's **CarPlay Audio App** entitlement
   `com.apple.developer.carplay-audio` and wait for approval.
3. Enable the approved capability in the app's App ID and provisioning profile;
   set the iOS target's Code Signing Entitlements to the proper entitlements file.
   Do not add or claim an entitlement without actual Apple approval.
4. Register an additional CarPlay scene configuration in the app target's
   existing `Info.plist` under `UIApplicationSceneManifest/UISceneConfigurations`:
   ```xml
   <key>CPTemplateApplicationSceneSessionRoleApplication</key>
   <array>
     <dict>
       <key>UISceneClassName</key>
       <string>CPTemplateApplicationScene</string>
       <key>UISceneConfigurationName</key>
       <string>AuraAmpCarPlay</string>
       <key>UISceneDelegateClassName</key>
       <string>$(PRODUCT_MODULE_NAME).AuraCarPlaySceneDelegate</string>
     </dict>
   </array>
   ```
5. Include `AuraCarPlaySceneDelegate.swift` in the iOS target and supply the
   real audio library/player implementing `AuraCarPlayMusicLibrary` from the
   iOS app. Register `AuraCarPlayIntegration.library` before CarPlay connects.
6. Configure `AVAudioSession` for audio playback and `MPNowPlayingInfoCenter`
   / `MPRemoteCommandCenter` in the actual iOS playback engine.
7. Test with Xcode CarPlay Simulator and a compatible vehicle, including offline
   play, queue switching, audio interruptions and steering-wheel controls.

## Safety and scope
CarPlay's driver-safe list templates, not a mirrored WebView, render the
vehicle UI. Music videos, karaoke and swipe discovery are not displayed.
The adapter contains **no demo music**, sign-in secrets, or unauthorized URLs.
Do not commit Apple provisioning profiles or signing private keys.

Official docs:
- https://developer.apple.com/documentation/carplay/requesting-carplay-entitlements
- https://developer.apple.com/documentation/carplay/displaying-content-in-carplay
