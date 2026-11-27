import SwiftUI
import UIKit
import AuraBoxIpad

/// Hosts the Compose UI from the Kotlin framework (ipad/src/iosMain/.../MainViewController.kt).
struct ContentView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        MainViewControllerKt.MainViewController(bridge: AppBridge.shared)
    }
    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}
