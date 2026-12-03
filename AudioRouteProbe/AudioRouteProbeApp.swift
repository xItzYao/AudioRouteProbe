import SwiftUI

@main
struct AudioRouteProbeApp: App {
    @StateObject private var probe = Probe()

    var body: some Scene {
        WindowGroup {
            ContentView(probe: probe)
        }
    }
}
