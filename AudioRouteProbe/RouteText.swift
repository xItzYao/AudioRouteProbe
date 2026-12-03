import Foundation

// 不依賴 AVFoundation 的小工具：CI 上用 swiftc 單獨編譯檢查（Tests/LogicCheck）

enum RouteKind: Equatable {
    case a2dp      // 立體聲高音質
    case hfp       // 通話模式：單聲道、窄頻
    case bleAudio  // 藍牙 LE
    case other
}

enum RouteText {
    /// AVAudioSession.Port 的 rawValue 分類
    static func kind(ofOutputPort raw: String) -> RouteKind {
        switch raw {
        case "BluetoothA2DPOutput": return .a2dp
        case "BluetoothHFP": return .hfp
        case "BluetoothLEOutput": return .bleAudio
        default: return .other
        }
    }

    /// 整條輸出路由的分類：只要有一個 HFP 就算 HFP
    static func kind(ofOutputs raws: [String]) -> RouteKind {
        let kinds = raws.map(kind(ofOutputPort:))
        if kinds.contains(.hfp) { return .hfp }
        if kinds.contains(.a2dp) { return .a2dp }
        if kinds.contains(.bleAudio) { return .bleAudio }
        return .other
    }

    static func label(_ kind: RouteKind) -> String {
        switch kind {
        case .a2dp: return "A2DP 立體聲（正常音質）"
        case .hfp: return "HFP 通話模式（會糊）"
        case .bleAudio: return "藍牙 LE Audio"
        case .other: return "非藍牙"
        }
    }

    /// OSStatus 錯誤碼：四個可列印字元就顯示成 '!pri' 這種樣子，否則顯示數字
    static func fourCC(_ code: Int) -> String {
        let v = UInt32(truncatingIfNeeded: code)
        let bytes = [UInt8(v >> 24 & 0xFF), UInt8(v >> 16 & 0xFF), UInt8(v >> 8 & 0xFF), UInt8(v & 0xFF)]
        if code > 0xFFFF, bytes.allSatisfy({ $0 >= 0x20 && $0 < 0x7F }) {
            return "'" + String(decoding: bytes, as: UTF8.self) + "'"
        }
        return String(code)
    }

    /// 常見的 AVAudioSession 錯誤碼說明
    static func explain(_ code: Int) -> String? {
        switch fourCC(code) {
        case "'!pri'": return "優先權不足（其他 App 的通話佔著）"
        case "'!int'": return "不能中斷其他 App（背景啟用不可混音被拒）"
        case "'!cat'": return "類別設定不合法"
        case "'!act'": return "工作階段忙碌中（還有聲音在跑）"
        case "'inac'": return "工作階段沒有啟用"
        case "'!rec'": return "無法開始錄音"
        case "'what'": return "未知錯誤"
        case "'!res'": return "資源不足"
        case "'siri'": return "Siri 正在錄音"
        case "'!pla'": return "無法開始播放"
        default:
            if code == -50 { return "參數錯誤（選項跟類別不相容）" }
            return nil
        }
    }

    static func routeChangeReason(_ raw: UInt) -> String {
        switch raw {
        case 0: return "未知"
        case 1: return "新裝置可用"
        case 2: return "舊裝置移除"
        case 3: return "類別改變"
        case 4: return "被覆寫"
        case 6: return "喚醒"
        case 7: return "目前類別沒有合適路由"
        case 8: return "路由設定改變"
        default: return "原因 \(raw)"
        }
    }

    static func interruptionReason(_ raw: UInt) -> String {
        switch raw {
        case 0: return "一般中斷"
        case 1: return "App 被暫停"
        case 2: return "內建麥克風被靜音"
        default: return "原因 \(raw)"
        }
    }
}

/// 自動搶回的節流：最短間隔，加上每分鐘上限（避免跟 Discord 無限拉扯）
struct ReassertThrottle {
    var minInterval: TimeInterval = 1.5
    var maxPerMinute: Int = 15
    private(set) var history: [TimeInterval] = []

    mutating func allow(at now: TimeInterval) -> Bool {
        history.removeAll { now - $0 >= 60 }
        if let last = history.last, now - last < minInterval { return false }
        if history.count >= maxPerMinute { return false }
        history.append(now)
        return true
    }
}
