import SwiftUI

@main
struct AudioRouteProbeApp: App {
    @StateObject private var probe: Probe
    @StateObject private var browsers: Browsers

    init() {
        let p = Probe()
        _probe = StateObject(wrappedValue: p)
        _browsers = StateObject(wrappedValue: Browsers(probe: p))
    }

    var body: some Scene {
        WindowGroup {
            TabView {
                BrowserTab(probe: probe, holder: browsers.discord)
                    .tabItem { Label("Discord", systemImage: "phone.bubble") }
                BrowserTab(probe: probe, holder: browsers.music)
                    .tabItem { Label("YT Music", systemImage: "music.note") }
                ContentView(probe: probe)
                    .tabItem { Label("檢測", systemImage: "waveform") }
            }
        }
    }
}
