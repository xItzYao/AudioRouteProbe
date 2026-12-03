import SwiftUI

struct ContentView: View {
    @ObservedObject var probe: Probe
    @State private var copied = false

    var body: some View {
        NavigationStack {
            Form {
                statusSection
                settingsSection
                actionSection
                markSection
                stepsSection
                logSection
            }
            .navigationTitle("音訊路由檢測")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItemGroup(placement: .topBarTrailing) {
                    Button(copied ? "已複製" : "複製記錄") {
                        UIPasteboard.general.string = probe.logText
                        copied = true
                        DispatchQueue.main.asyncAfter(deadline: .now() + 1.5) { copied = false }
                    }
                    ShareLink(item: probe.logURL) {
                        Image(systemName: "square.and.arrow.up")
                    }
                }
            }
        }
        .onChange(of: probe.testTone) { _, _ in probe.updateTone() }
    }

    // MARK: 目前狀態

    private var routeColor: Color {
        switch probe.routeKind {
        case .a2dp: return .green
        case .hfp: return .red
        case .bleAudio: return .blue
        case .other: return .gray
        }
    }

    private var statusSection: some View {
        Section("目前狀態") {
            Text(RouteText.label(probe.routeKind))
                .font(.title3.bold())
                .foregroundStyle(routeColor)
            row("輸出", probe.outputText)
            row("輸入", probe.inputText)
            row("取樣率", "\(Int(probe.sampleRate)) Hz（HFP 通常是 16000 或 8000）")
            row("輸出聲道", "\(probe.outputChannels)")
            row("其他 App 播放中", probe.otherAudioPlaying ? "是" : "否")
            row("本 App 工作階段", probe.sessionActive ? "啟用中" : "未啟用")
            row("本 App 音訊引擎", probe.engineRunning ? "執行中" : "停止")
            if probe.micOn && probe.engineRunning {
                HStack {
                    Text("麥克風音量").foregroundStyle(.secondary)
                    ProgressView(value: Double(probe.micLevel))
                }
            }
            if probe.reassertCount > 0 {
                row("重新請求次數", "\(probe.reassertCount)")
            }
        }
    }

    private func row(_ title: String, _ value: String) -> some View {
        HStack(alignment: .top) {
            Text(title).foregroundStyle(.secondary)
            Spacer()
            Text(value).multilineTextAlignment(.trailing).font(.callout)
        }
    }

    // MARK: 設定

    private var settingsSection: some View {
        Section {
            Picker("類別", selection: $probe.category) {
                ForEach(Probe.Category.allCases) { Text($0.title).tag($0) }
            }
            Toggle("可混音（不打斷 YT Music／Discord）", isOn: $probe.mixWithOthers)
            if probe.category == .playAndRecord {
                Toggle("允許藍牙 A2DP 輸出", isOn: $probe.allowA2DP)
                Toggle("允許藍牙通話麥克風（HFP）", isOn: $probe.allowHFP)
                Toggle("指定 iPhone 內建麥克風", isOn: $probe.preferBuiltInMic)
                Toggle("實際開麥克風收音", isOn: $probe.micOn)
            }
            Toggle("播放左右聲道測試音", isOn: $probe.testTone)
            Toggle("路由變 HFP 時自動搶回", isOn: $probe.autoReassert)
        } header: {
            Text("設定")
        } footer: {
            Text("改完要按「套用並啟用」才生效（測試音和自動搶回除外）。關掉「可混音」再啟用，YT Music 會被停掉：這時改用測試音當音樂來聽。")
        }
    }

    private var actionSection: some View {
        Section {
            Button("套用並啟用") { probe.apply() }
            Button("手動重新請求一次") { probe.reassert(trigger: "手動") }
            Button("停用工作階段", role: .destructive) { probe.deactivate() }
        }
    }

    private var markSection: some View {
        Section {
            Button("🎵 現在音樂聽起來正常") { probe.mark("聽起來正常") }
            Button("🌫️ 現在音樂聽起來很糊") { probe.mark("聽起來很糊") }
            Button("📞 剛加入 Discord 語音") { probe.mark("加入 Discord 語音") }
            Button("📴 剛離開 Discord 語音") { probe.mark("離開 Discord 語音") }
        } header: {
            Text("標記（用耳朵判斷的結果記進記錄）")
        }
    }

    private var stepsSection: some View {
        Section {
            DisclosureGroup("測試步驟") {
                VStack(alignment: .leading, spacing: 8) {
                    Text("**測試 A：基準**　不開 Discord，打開「實際開麥克風收音」，按「套用並啟用」。如果上面還是綠色 A2DP，代表「自己的 App 用 iPhone 麥克風＋耳機高音質」做得到。")
                    Text("**測試 B：搶回**　用預設設定（可混音）按「套用並啟用」，打開「自動搶回」。YT Music 開始播歌，再到 Safari 加入 Discord 語音，聽音樂有沒有變糊，按標記。")
                    Text("**測試 C：不可混音**　關掉「可混音」、打開測試音，按「套用並啟用」，再加入 Discord 語音。注意 Discord 那邊還聽不聽得到對方、對方聽不聽得到你。")
                    Text("每個測試做完都回來看一下記錄，最後按右上角分享或「複製記錄」傳給 Claude。")
                }
                .font(.callout)
                .padding(.vertical, 4)
            }
        }
    }

    // MARK: 記錄

    private var logSection: some View {
        Section {
            ForEach(Array(probe.lines.suffix(300).reversed().enumerated()), id: \.offset) { _, line in
                Text(line)
                    .font(.system(.caption2, design: .monospaced))
                    .textSelection(.enabled)
            }
        } header: {
            HStack {
                Text("記錄（最新在上，共 \(probe.lines.count) 行）")
                Spacer()
                Button("清除") { probe.clearLog() }
                    .font(.caption)
            }
        }
    }
}
