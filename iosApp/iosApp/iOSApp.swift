import ComposeApp
import SwiftUI

@main
struct iOSApp: App {
    init() {
        // Logging, Last.fm and Koin, before the first Compose view asks for a view model.
        StartupKt.startLimusic()
    }

    var body: some Scene {
        WindowGroup {
            ContentView()
        }
    }
}
