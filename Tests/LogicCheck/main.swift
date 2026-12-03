import Foundation

// 跟 AudioRouteProbe/RouteText.swift 一起用 swiftc 編譯：CI 上不需要模擬器

var failures = 0
func check(_ ok: Bool, _ what: String) {
    if ok { print("ok   \(what)") } else { print("FAIL \(what)"); failures += 1 }
}

check(RouteText.kind(ofOutputPort: "BluetoothA2DPOutput") == .a2dp, "A2DP port")
check(RouteText.kind(ofOutputPort: "BluetoothHFP") == .hfp, "HFP port")
check(RouteText.kind(ofOutputPort: "Speaker") == .other, "speaker is other")
check(RouteText.kind(ofOutputs: ["BluetoothA2DPOutput", "BluetoothHFP"]) == .hfp, "any HFP wins")
check(RouteText.kind(ofOutputs: []) == .other, "empty route")

check(RouteText.fourCC(561017449) == "'!pri'", "insufficient priority four-cc")
check(RouteText.fourCC(560557684) == "'!int'", "cannot interrupt others four-cc")
check(RouteText.fourCC(-50) == "-50", "negative code stays numeric")
check(RouteText.fourCC(0) == "0", "zero stays numeric")
check(RouteText.explain(561017449) != nil, "explains !pri")
check(RouteText.explain(-50) != nil, "explains -50")
check(RouteText.explain(12345) == nil, "unknown code has no explanation")

var t = ReassertThrottle()
check(t.allow(at: 0), "first attempt allowed")
check(!t.allow(at: 1), "too soon after the last")
check(t.allow(at: 2), "after the minimum interval")
var full = ReassertThrottle()
var allowed = 0
for i in 0..<40 where full.allow(at: Double(i) * 2) { allowed += 1 }
// 每 2 秒試一次、共 80 秒：前 30 秒放 15 次，到第 60 秒才開始一次次放回來（60…78 秒共 10 次）
check(allowed == 25, "sliding one-minute window over 80 s (got \(allowed))")
var burst = ReassertThrottle()
var inMinute = 0
for i in 0..<30 where burst.allow(at: Double(i) * 1.6) { inMinute += 1 }
check(inMinute == burst.maxPerMinute, "capped at \(burst.maxPerMinute) within ~48 s")
check(burst.allow(at: 29 * 1.6 + 61) , "allowed again once the minute has passed")

if failures > 0 {
    print("\(failures) check(s) failed")
    exit(1)
}
print("all checks passed")
