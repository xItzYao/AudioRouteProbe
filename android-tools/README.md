# Android 工具（Pixel，adb shell 權限）

`HfpTool` 以 adb shell 的身分執行（`app_process`），用 shell 才有的系統權限：

| 指令 | 作用 |
|---|---|
| `status` | 看耳機「通話（HFP）」目前允許還是禁止 |
| `off` / `on` | 關掉／打開耳機的通話功能，只留音樂（A2DP）。等於舊版 Android 藍牙設定的「電話通話」開關 |
| `daemon` | **背景程式**：在 127.0.0.1:47123 等「跑步混音」App（`android-app/`）下指令。開啟時關掉耳機 HFP，並分兩路攔下通話語音（Discord）和媒體（YT Music），乘上倍率後混成一條媒體播放，指定送到耳機 A2DP |

`status`／`off`／`on` 的第二個參數是耳機名稱關鍵字（必填）。`daemon` 的可以省略：省略時用 App 裡選的耳機，App 選「自動」就用開啟跑步模式時連著的那一副。

## 用法

```powershell
.\build.ps1      # 編譯並推到 /data/local/tmp/hfptool.dex
.\start.ps1      # 啟動（或重新啟動）背景程式；手機重開機後要再執行一次
```

之後用手機上的「跑步混音」App 開關、調音量。背景程式只接受這個 App 和 adb shell 的連線（從 `/proc/net/tcp` 查連線的 uid）。

- 協定是一行一個指令：`status`、`on`、`off`、`devices`、`select <藍牙位址>|auto`、`set master|voice|music <倍率>`。用 adb 測：`adb shell "echo status | timeout 3 nc 127.0.0.1 47123"`
- 倍率和選的耳機存在 `/data/local/tmp/mix.conf`，背景程式重開會沿用。
- 背景程式拔掉傳輸線也會繼續跑。它被結束時系統自動撤銷攔截；下次啟動時如果發現耳機通話停在關閉，會自動打開。
- `stubs/` 是 `AudioPolicy` 等系統 API 的空殼，只用來編譯，不會打包進 dex。
- 停止背景程式要用它自己的 PID（`start.ps1` 就是這樣做）。不要用 `pkill -f`（會連下指令的 shell 一起殺掉），也不要 `kill $(pidof app_process)`（別的 App 也可能用 app_process）。

## 已測過、不要再試

- **只關 HFP**：X200BT 只剩 A2DP 時，Discord 通話中**所有聲音（含 YT Music）**都改從手機出來。
- **把通話策略（STRATEGY_PHONE）的偏好裝置設成 A2DP**（`setPreferredDeviceForStrategy`）：Pixel 7 Pro／Android 17
  會讓 system_server 當掉並重啟（Telecom 的 `CallAudioRouteController.getPreferredDeviceAudioRoute` 遇到 A2DP 會 NullPointerException），
  通話也會中斷。
