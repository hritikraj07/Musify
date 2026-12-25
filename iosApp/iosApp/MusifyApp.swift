import SwiftUI
import MusifyShared

@main
struct MusifyApp: App {
    private let audioDriver = AVFoundationPlaybackEngine()

    init() {
        let bridge = IosAppBootstrap.shared.initialize(audioDriver: audioDriver)
        audioDriver.bridge = bridge
    }

    var body: some Scene {
        WindowGroup {
            ComposeRootView()
                .ignoresSafeArea(.keyboard)
        }
    }
}

struct ComposeRootView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        MainViewControllerKt.MainViewController()
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}
