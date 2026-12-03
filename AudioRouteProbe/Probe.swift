import AVFoundation
import Combine
import UIKit

/// 管理這個 App 自己的音訊工作階段，並記錄系統路由的每一次變化。
/// 所有狀態都在主執行緒改（通知用 queue: .main，麥克風音量用 DispatchQueue.main）。
final class Probe: ObservableObject {
    enum Category: String, CaseIterable, Identifiable {
        case playback, playAndRecord
        var id: String { rawValue }
        var title: String { self == .playback ? "只播放（playback）" : "播放＋錄音（playAndRecord）" }
        var av: AVAudioSession.Category { self == .playback ? .playback : .playAndRecord }
    }

    // MARK: 設定（按「套用並啟用」才生效；測試音即時生效）

    @Published var category: Category = .playAndRecord
    @Published var mixWithOthers = true
    @Published var allowA2DP = true
    @Published var allowHFP = false
    @Published var preferBuiltInMic = true
    @Published var micOn = false
    @Published var testTone = false
    @Published var autoReassert = false

    // MARK: 狀態

    @Published private(set) var sessionActive = false
    @Published private(set) var engineRunning = false
    @Published private(set) var outputText = "—"
    @Published private(set) var inputText = "—"
    @Published private(set) var routeKind: RouteKind = .other
    @Published private(set) var sampleRate: Double = 0
    @Published private(set) var outputChannels = 0
    @Published private(set) var otherAudioPlaying = false
    @Published private(set) var micLevel: Float = 0
    @Published private(set) var lines: [String] = []
    @Published private(set) var reassertCount = 0

    let logURL: URL

    private let session = AVAudioSession.sharedInstance()
    private var engine = AVAudioEngine()
    private var player = AVAudioPlayerNode()
    private var engineObserver: NSObjectProtocol?
    private var throttle = ReassertThrottle()
    private var pendingReassert = false
    private var timer: Timer?
    private var lastRouteSummary = ""
    private var lastOtherAudio: Bool?
    private let clock = DateFormatter()
    private let bufferFormat = AVAudioFormat(standardFormatWithSampleRate: 48000, channels: 2)!

    init() {
        let docs = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
        logURL = docs.appendingPathComponent("AudioRouteProbe-log.txt")
        clock.dateFormat = "HH:mm:ss.SSS"
        clock.locale = Locale(identifier: "en_US_POSIX")

        let day = DateFormatter()
        day.dateFormat = "yyyy-MM-dd"
        log("===== 啟動 \(day.string(from: Date()))　iOS \(UIDevice.current.systemVersion)　\(Self.modelCode()) =====")
        observe()
        refresh()
        timer = Timer.scheduledTimer(withTimeInterval: 1, repeats: true) { [weak self] _ in
            self?.refresh()
        }
    }

    // MARK: 操作

    /// 依目前設定設定類別、啟用工作階段、指定麥克風、重建音訊引擎
    func apply() {
        log("— 套用設定：\(settingsText())")
        if category == .playAndRecord {
            AVAudioApplication.requestRecordPermission { [weak self] granted in
                DispatchQueue.main.async {
                    if !granted { self?.log("⚠️ 沒有麥克風權限：playAndRecord 可能啟用失敗，請到設定開啟") }
                    self?.configureAndActivate(step: "套用")
                    self?.rebuildEngine()
                    self?.refresh()
                }
            }
        } else {
            configureAndActivate(step: "套用")
            rebuildEngine()
            refresh()
        }
    }

    func deactivate() {
        stopEngine()
        do {
            try session.setActive(false, options: .notifyOthersOnDeactivation)
            log("停用工作階段 → 成功")
        } catch {
            logError("停用工作階段", error)
        }
        sessionActive = false
        refresh()
    }

    /// 手動或自動：再請求一次（類別＋啟用＋麥克風），引擎停了就重開
    func reassert(trigger: String) {
        reassertCount += 1
        log("↻ 重新請求（\(trigger)，第 \(reassertCount) 次）")
        // 先只換麥克風：通話在本 App 的網頁裡時，這樣最不會打斷通話
        if category == .playAndRecord && preferBuiltInMic,
           let mic = session.availableInputs?.first(where: { $0.portType == .builtInMic }) {
            do {
                try session.setPreferredInput(mic)
                log("  先只指定內建麥克風 → 成功")
            } catch {
                logError("  先只指定內建麥克風", error)
            }
            refresh()
            if routeKind != .hfp {
                log("  結果：\(RouteText.label(routeKind))，\(Int(sampleRate)) Hz（只換麥克風就夠了）")
                return
            }
        }
        configureAndActivate(step: "重新請求")
        if !engine.isRunning { rebuildEngine() }
        refresh()
        log("  結果：\(RouteText.label(routeKind))，\(Int(sampleRate)) Hz")
    }

    func mark(_ note: String) {
        refresh()
        log("【標記】\(note)　（此刻：\(RouteText.label(routeKind))，\(Int(sampleRate)) Hz，輸出 \(outputChannels) 聲道）")
    }

    func updateTone() {
        guard engine.isRunning else { return }
        player.stop()
        player.scheduleBuffer(makeBuffer(), at: nil, options: .loops)
        player.play()
        log(testTone ? "測試音：開（左耳 660 Hz、右耳 880 Hz 輪流）" : "測試音：關（改放無聲）")
    }

    func clearLog() {
        lines.removeAll()
        try? Data().write(to: logURL)
        log("記錄已清除")
    }

    var logText: String { lines.joined(separator: "\n") }

    // MARK: 工作階段

    private func options() -> AVAudioSession.CategoryOptions {
        var o: AVAudioSession.CategoryOptions = []
        if mixWithOthers { o.insert(.mixWithOthers) }
        if category == .playAndRecord {
            if allowA2DP { o.insert(.allowBluetoothA2DP) }
            if allowHFP { o.insert(.allowBluetooth) }
        }
        return o
    }

    private func settingsText() -> String {
        var parts = [category.rawValue]
        parts.append(mixWithOthers ? "可混音" : "不可混音")
        if category == .playAndRecord {
            if allowA2DP { parts.append("允許A2DP") }
            if allowHFP { parts.append("允許HFP") }
            if preferBuiltInMic { parts.append("指定內建麥克風") }
            if micOn { parts.append("麥克風收音") }
        }
        if autoReassert { parts.append("自動搶回") }
        return parts.joined(separator: "、")
    }

    private func configureAndActivate(step: String) {
        do {
            try session.setCategory(category.av, mode: .default, options: options())
            log("  \(step)：設定類別 → 成功")
        } catch {
            logError("  \(step)：設定類別", error)
        }
        do {
            try session.setActive(true)
            sessionActive = true
            log("  \(step)：啟用工作階段 → 成功")
        } catch {
            sessionActive = false
            logError("  \(step)：啟用工作階段", error)
        }
        guard category == .playAndRecord else { return }
        if preferBuiltInMic {
            guard let mic = session.availableInputs?.first(where: { $0.portType == .builtInMic }) else {
                log("  \(step)：找不到內建麥克風")
                return
            }
            do {
                try session.setPreferredInput(mic)
                log("  \(step)：指定內建麥克風 → 成功")
            } catch {
                logError("  \(step)：指定內建麥克風", error)
            }
        } else {
            try? session.setPreferredInput(nil)
        }
    }

    // MARK: 音訊引擎（播無聲或測試音，讓 App 在背景活著；需要時開麥克風）

    private func stopEngine() {
        if let o = engineObserver { NotificationCenter.default.removeObserver(o) }
        engineObserver = nil
        player.stop()
        engine.stop()
        engineRunning = false
        micLevel = 0
    }

    private func rebuildEngine() {
        stopEngine()
        // 每次都換新的引擎：碰過 inputNode 的引擎在 playback 類別下會啟動失敗
        engine = AVAudioEngine()
        player = AVAudioPlayerNode()
        engine.attach(player)
        engine.connect(player, to: engine.mainMixerNode, format: bufferFormat)

        if category == .playAndRecord && micOn {
            let input = engine.inputNode
            let fmt = input.outputFormat(forBus: 0)
            if fmt.sampleRate > 0 && fmt.channelCount > 0 {
                input.installTap(onBus: 0, bufferSize: 1024, format: fmt) { [weak self] buf, _ in
                    guard let data = buf.floatChannelData?[0] else { return }
                    let n = Int(buf.frameLength)
                    var sum: Float = 0
                    for i in 0..<n { sum += data[i] * data[i] }
                    let rms = n > 0 ? (sum / Float(n)).squareRoot() : 0
                    DispatchQueue.main.async { self?.micLevel = min(1, rms * 8) }
                }
                log("  麥克風收音：\(Int(fmt.sampleRate)) Hz，\(fmt.channelCount) 聲道")
            } else {
                log("  麥克風收音：沒有可用的輸入（格式 \(fmt.sampleRate) Hz / \(fmt.channelCount) 聲道）")
            }
        }

        engineObserver = NotificationCenter.default.addObserver(
            forName: .AVAudioEngineConfigurationChange, object: engine, queue: .main
        ) { [weak self] _ in
            guard let self else { return }
            self.log("音訊引擎設定改變（引擎被系統停止）")
            self.engineRunning = false
            if self.sessionActive {
                self.rebuildEngine()
                self.refresh()
            }
        }

        do {
            engine.prepare()
            try engine.start()
            player.scheduleBuffer(makeBuffer(), at: nil, options: .loops)
            player.play()
            engineRunning = true
            log("  音訊引擎啟動 → 成功（\(testTone ? "測試音" : "無聲")）")
        } catch {
            engineRunning = false
            logError("  音訊引擎啟動", error)
        }
    }

    /// 2 秒循環：測試音＝第 1 秒左耳 660 Hz、第 2 秒右耳 880 Hz。HFP 是單聲道，兩個音會都在正中間
    private func makeBuffer() -> AVAudioPCMBuffer {
        let rate = bufferFormat.sampleRate
        let frames = AVAudioFrameCount(rate * 2)
        let buf = AVAudioPCMBuffer(pcmFormat: bufferFormat, frameCapacity: frames)!
        buf.frameLength = frames
        let left = buf.floatChannelData![0]
        let right = buf.floatChannelData![1]
        let half = Int(rate)
        let ramp = Int(rate * 0.02)
        for i in 0..<Int(frames) {
            left[i] = 0
            right[i] = 0
            guard testTone else { continue }
            let pos = i % half
            let fade = Float(min(1, Double(min(pos, half - 1 - pos)) / Double(ramp)))
            let freq = i < half ? 660.0 : 880.0
            let v = Float(sin(2 * Double.pi * freq * Double(i) / rate)) * 0.12 * fade
            if i < half { left[i] = v } else { right[i] = v }
        }
        return buf
    }

    // MARK: 監看

    private func observe() {
        let nc = NotificationCenter.default
        nc.addObserver(forName: AVAudioSession.routeChangeNotification, object: nil, queue: .main) { [weak self] n in
            self?.onRouteChange(n)
        }
        nc.addObserver(forName: AVAudioSession.interruptionNotification, object: nil, queue: .main) { [weak self] n in
            self?.onInterruption(n)
        }
        nc.addObserver(forName: AVAudioSession.silenceSecondaryAudioHintNotification, object: nil, queue: .main) { [weak self] n in
            let raw = n.userInfo?[AVAudioSessionSilenceSecondaryAudioHintTypeKey] as? UInt ?? 99
            self?.log("其他 App 要求靜音次要音訊：\(raw == 1 ? "開始" : raw == 0 ? "結束" : "\(raw)")")
        }
        nc.addObserver(forName: AVAudioSession.mediaServicesWereResetNotification, object: nil, queue: .main) { [weak self] _ in
            guard let self else { return }
            self.log("⚠️ 系統音訊服務重置")
            self.sessionActive = false
            self.engineRunning = false
        }
        nc.addObserver(forName: UIApplication.didEnterBackgroundNotification, object: nil, queue: .main) { [weak self] _ in
            self?.log("App 進入背景")
        }
        nc.addObserver(forName: UIApplication.willEnterForegroundNotification, object: nil, queue: .main) { [weak self] _ in
            self?.log("App 回到前景")
        }
    }

    private func onRouteChange(_ n: Notification) {
        let reason = n.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt ?? 0
        let previous = n.userInfo?[AVAudioSessionRouteChangePreviousRouteKey] as? AVAudioSessionRouteDescription
        let before = previous.map { describe($0.outputs) } ?? "?"
        log("路由改變（\(RouteText.routeChangeReason(reason))）原本輸出：\(before)")
        refresh()
        scheduleAutoReassert(trigger: "路由變成 HFP")
    }

    private func onInterruption(_ n: Notification) {
        guard let raw = n.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt,
              let type = AVAudioSession.InterruptionType(rawValue: raw) else { return }
        let reasonRaw = n.userInfo?[AVAudioSessionInterruptionReasonKey] as? UInt
        let reason = reasonRaw.map { "，\(RouteText.interruptionReason($0))" } ?? ""
        switch type {
        case .began:
            sessionActive = false
            log("⛔️ 被中斷（開始\(reason)）")
        case .ended:
            let opt = n.userInfo?[AVAudioSessionInterruptionOptionKey] as? UInt ?? 0
            let resume = AVAudioSession.InterruptionOptions(rawValue: opt).contains(.shouldResume)
            log("中斷結束（系統\(resume ? "建議" : "沒建議")恢復）")
            if autoReassert { reassert(trigger: "中斷結束") }
        @unknown default:
            log("中斷：未知類型 \(raw)")
        }
        refresh()
    }

    private func scheduleAutoReassert(trigger: String) {
        guard autoReassert, routeKind == .hfp, !pendingReassert else { return }
        pendingReassert = true
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.3) { [weak self] in
            guard let self else { return }
            self.pendingReassert = false
            guard self.autoReassert, self.routeKind == .hfp else { return }
            if self.throttle.allow(at: Date().timeIntervalSince1970) {
                self.reassert(trigger: trigger)
            } else if self.throttle.history.count >= self.throttle.maxPerMinute {
                self.log("自動搶回：一分鐘內已試 \(self.throttle.maxPerMinute) 次，先暫停")
            }
        }
    }

    /// 讀目前路由；跟上次不同就記一筆（通知漏掉的也會被輪詢抓到）
    func refresh() {
        let route = session.currentRoute
        outputText = describe(route.outputs)
        inputText = describe(route.inputs)
        routeKind = RouteText.kind(ofOutputs: route.outputs.map { $0.portType.rawValue })
        sampleRate = session.sampleRate
        outputChannels = session.outputNumberOfChannels
        otherAudioPlaying = session.isOtherAudioPlaying

        let summary = "輸出 \(outputText)｜輸入 \(inputText)｜\(Int(sampleRate)) Hz｜\(outputChannels) 聲道"
        if summary != lastRouteSummary {
            lastRouteSummary = summary
            log("▶︎ \(RouteText.label(routeKind))｜\(summary)")
            scheduleAutoReassert(trigger: "輪詢發現 HFP")
        }
        if lastOtherAudio != otherAudioPlaying {
            lastOtherAudio = otherAudioPlaying
            log("其他 App 正在播放：\(otherAudioPlaying ? "是" : "否")")
        }
    }

    private func describe(_ ports: [AVAudioSessionPortDescription]) -> String {
        if ports.isEmpty { return "（無）" }
        return ports.map { "\($0.portName)［\($0.portType.rawValue)，\($0.channels?.count ?? 0)ch］" }
            .joined(separator: " + ")
    }

    // MARK: 記錄

    func log(_ s: String) {
        let line = "\(clock.string(from: Date())) \(s)"
        lines.append(line)
        if lines.count > 3000 { lines.removeFirst(500) }
        let data = Data((line + "\n").utf8)
        if let h = try? FileHandle(forWritingTo: logURL) {
            h.seekToEndOfFile()
            h.write(data)
            try? h.close()
        } else {
            try? data.write(to: logURL)
        }
    }

    private func logError(_ step: String, _ error: Error) {
        let ns = error as NSError
        let code = RouteText.fourCC(ns.code)
        let why = RouteText.explain(ns.code).map { "：\($0)" } ?? ""
        log("\(step) → ❌ 失敗 \(code)\(why)")
    }

    private static func modelCode() -> String {
        var info = utsname()
        uname(&info)
        return withUnsafeBytes(of: &info.machine) { raw in
            String(decoding: raw.prefix { $0 != 0 }, as: UTF8.self)
        }
    }
}
