# Android 工具（Pixel，adb shell 權限）

`HfpTool` 以 adb shell 的身分執行（`app_process`），用 shell 才有的系統權限：

| 指令 | 作用 |
|---|---|
| `status` | 看耳機「通話（HFP）」目前允許還是禁止 |
| `off` / `on` | 關掉／打開耳機的通話功能，只留音樂（A2DP）。等於舊版 Android 藍牙設定的「電話通話」開關 |
| `mix` | **混音轉送**：分兩路攔下通話語音（Discord）和媒體（YT Music），各自乘上倍率後混成一條媒體播放，指定送到耳機 A2DP。通話中手機音量鍵（通話音量）當整體音量 |

第二個參數是耳機名稱關鍵字，預設 `X200BT`。

## 用法

```powershell
.\build.ps1      # 編譯並推到 /data/local/tmp/hfptool.dex
adb shell "CLASSPATH=/data/local/tmp/hfptool.dex app_process / HfpTool off"
adb shell "CLASSPATH=/data/local/tmp/hfptool.dex setsid nohup app_process / HfpTool mix > /data/local/tmp/mix.log 2>&1 < /dev/null &"
adb shell cat /data/local/tmp/mix.log                       # 看轉送狀態
adb shell "ps -A -o PID,ARGS | grep 'HfpTool mi[x]'"           # 找轉送程式的 PID，再 adb shell kill <PID>
# 不要用 pkill -f（會連自己的 shell 一起殺掉），也不要 kill $(pidof app_process)（別的 App 也可能用 app_process）
adb shell "CLASSPATH=/data/local/tmp/hfptool.dex app_process / HfpTool on"
```

- 倍率設定檔 `/data/local/tmp/mix.conf`：`voice=2.0`（通話語音倍率）、`music=0.6`（通話中的音樂倍率），每行一個，每秒重讀、改了立刻生效。
- `mix` 拔掉傳輸線也會繼續跑；手機重開機就要再啟動一次。程式結束時系統自動撤銷攔截。
- `stubs/` 是 `AudioPolicy` 等系統 API 的空殼，只用來編譯，不會打包進 dex。

## 已測過、不要再試

- **只關 HFP**：X200BT 只剩 A2DP 時，Discord 通話中**所有聲音（含 YT Music）**都改從手機出來。
- **把通話策略（STRATEGY_PHONE）的偏好裝置設成 A2DP**（`setPreferredDeviceForStrategy`）：Pixel 7 Pro／Android 17
  會讓 system_server 當掉並重啟（Telecom 的 `CallAudioRouteController.getPreferredDeviceAudioRoute` 遇到 A2DP 會 NullPointerException），
  通話也會中斷。
