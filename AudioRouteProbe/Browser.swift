import SwiftUI
import WebKit

/// App 內建瀏覽器：Discord 網頁版在這個 App 裡通話，音訊工作階段就是這個 App 自己的，
/// 不像 Discord App／Safari 那樣搶不回來（'!pri'）。
enum Site {
    case discord, music

    var name: String { self == .discord ? "Discord" : "YT Music" }
    var url: URL {
        URL(string: self == .discord ? "https://discord.com/app" : "https://music.youtube.com")!
    }
    /// Discord 在手機版網頁只會叫你裝 App：用電腦版
    var desktop: Bool { self == .discord }
}

final class WebHolder: NSObject, WKUIDelegate, WKNavigationDelegate {
    static let desktopUA = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Safari/605.1.15"

    let webView: WKWebView
    let site: Site
    weak var probe: Probe?

    init(site: Site, probe: Probe) {
        self.site = site
        self.probe = probe
        let config = WKWebViewConfiguration()
        config.allowsInlineMediaPlayback = true
        config.mediaTypesRequiringUserActionForPlayback = []
        config.websiteDataStore = .default()
        if site.desktop { config.defaultWebpagePreferences.preferredContentMode = .desktop }
        webView = WKWebView(frame: .zero, configuration: config)
        super.init()
        if site.desktop { webView.customUserAgent = Self.desktopUA }
        webView.uiDelegate = self
        webView.navigationDelegate = self
        webView.allowsBackForwardNavigationGestures = true
        webView.load(URLRequest(url: site.url))
    }

    func reload() {
        if webView.url == nil { webView.load(URLRequest(url: site.url)) } else { webView.reload() }
    }

    // 網頁要麥克風：直接允許（系統第一次還是會跳出 iOS 的權限詢問）
    func webView(_ webView: WKWebView, requestMediaCapturePermissionFor origin: WKSecurityOrigin,
                 initiatedByFrame frame: WKFrameInfo, type: WKMediaCaptureType,
                 decisionHandler: @escaping (WKPermissionDecision) -> Void) {
        let what: String
        switch type {
        case .microphone: what = "麥克風"
        case .camera: what = "相機"
        case .cameraAndMicrophone: what = "相機＋麥克風"
        @unknown default: what = "媒體"
        }
        probe?.log("🌐 \(site.name) 要求\(what)（\(origin.host)）→ 允許")
        decisionHandler(.grant)
    }

    // 另開視窗的連結（登入、驗證）就在同一頁開
    func webView(_ webView: WKWebView, createWebViewWith configuration: WKWebViewConfiguration,
                 for navigationAction: WKNavigationAction, windowFeatures: WKWindowFeatures) -> WKWebView? {
        if navigationAction.targetFrame == nil { webView.load(navigationAction.request) }
        return nil
    }

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        probe?.log("🌐 \(site.name) 載入完成（\(webView.url?.host ?? "?")）")
    }

    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) {
        probe?.log("🌐 \(site.name) 載入失敗：\(error.localizedDescription)")
    }

    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
        probe?.log("🌐 \(site.name) 連不上：\(error.localizedDescription)")
    }

    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) {
        probe?.log("⚠️ \(site.name) 網頁程序被系統結束，重新載入")
        webView.reload()
    }
}

/// 兩個瀏覽器分頁都留在記憶體裡：切分頁時 Discord 通話不會斷
final class Browsers: ObservableObject {
    private let probe: Probe
    private(set) lazy var discord = WebHolder(site: .discord, probe: probe)
    private(set) lazy var music = WebHolder(site: .music, probe: probe)

    init(probe: Probe) { self.probe = probe }

    func holder(_ site: Site) -> WebHolder { site == .discord ? discord : music }
}

struct WebContainer: UIViewRepresentable {
    let webView: WKWebView
    func makeUIView(context: Context) -> WKWebView { webView }
    func updateUIView(_ uiView: WKWebView, context: Context) {}
}

struct BrowserTab: View {
    @ObservedObject var probe: Probe
    let holder: WebHolder

    var body: some View {
        VStack(spacing: 0) {
            RouteBar(probe: probe, reload: holder.reload)
            WebContainer(webView: holder.webView)
        }
        .onAppear {
            // 第一次進瀏覽器：先把本 App 的工作階段設成「iPhone 麥克風＋A2DP」，並打開自動修正
            if !probe.sessionActive {
                probe.autoReassert = true
                probe.apply()
            }
        }
    }
}

/// 瀏覽器上方的狀態列：綠色＝A2DP 正常，紅色＝HFP 會糊
struct RouteBar: View {
    @ObservedObject var probe: Probe
    let reload: () -> Void

    private var color: Color {
        switch probe.routeKind {
        case .a2dp: return .green
        case .hfp: return .red
        case .bleAudio: return .blue
        case .other: return .gray
        }
    }

    var body: some View {
        VStack(spacing: 6) {
            HStack(spacing: 8) {
                Circle().fill(color).frame(width: 10, height: 10)
                Text("\(RouteText.label(probe.routeKind))・\(Int(probe.sampleRate)) Hz")
                    .font(.subheadline.bold())
                    .foregroundStyle(color)
                Spacer()
                Toggle(isOn: $probe.autoReassert) {
                    Text("自動修正").font(.caption)
                }
                .fixedSize()
            }
            HStack {
                Button("修正成 A2DP") { probe.reassert(trigger: "手動") }
                Button("重新整理網頁") { reload() }
                Spacer()
                Text("修正 \(probe.reassertCount) 次").font(.caption2).foregroundStyle(.secondary)
            }
            .buttonStyle(.bordered)
            .font(.caption)
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 8)
        .background(color.opacity(0.12))
    }
}
