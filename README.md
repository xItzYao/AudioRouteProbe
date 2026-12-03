# 跑步混音（RunMixer）

一邊跑步、一邊在 Discord 通話、一邊聽 YT Music，而且**音樂不會變糊**。

> **English summary** — On classic Bluetooth headsets, joining a voice call switches the headset to HFP (16 kHz mono), so music turns muddy. RunMixer turns off the headset's call profile, captures call audio and media from other apps with Android's `AudioPolicy` loopback, mixes them, and plays the result to the headset over A2DP (stereo). Your voice uses the phone's microphone. It runs as an `adb shell` background process (needs a computer once after every reboot), controlled by a small app. Tested only on a Pixel 7 Pro with Android 17. iOS was investigated and is not possible (see below).

## 為什麼音樂會變糊

傳統藍牙耳機有兩種模式：

| 模式 | 用途 | 音質 |
|---|---|---|
| **A2DP** | 聽音樂 | 44.1／48 kHz 立體聲 |
| **HFP** | 通話（要用耳機麥克風） | 16 kHz 單聲道，舊耳機 8 kHz |

只要一加入通話，手機就把耳機切到 HFP，所有聲音（包括音樂）都變成電話音質。支援 LE Audio（LC3）的耳機沒有這個問題，但很多耳機不支援。

## 做法

1. 關掉耳機的「通話（HFP）」功能，耳機只剩 A2DP。Discord 改用**手機麥克風**收你的聲音。
2. 只關 HFP 還不夠：通話中 Android 會把所有聲音改從手機喇叭出來。所以背景程式用 `AudioPolicy` 把其他 App 的**通話語音**和**媒體**攔下來，分別乘上音量倍率，混成一條「媒體」播放，指定送到耳機的 A2DP。
3. 「跑步混音」App 負責開關、選耳機、調整三個音量（整體、朋友聲音、通話時的音樂）。手機的音量鍵對轉送的聲音沒有作用，請用 App 裡的「整體音量」。

背景程式需要 `adb shell` 才有的系統權限（攔截其他 App 的聲音、修改藍牙設定），所以要用電腦啟動。**不需要 root。**

## 需求

- Android 手機，**只在 Pixel 7 Pro／Android 17 測試過**。其他手機或版本可能不能用（廠商可能改過音訊或藍牙）。
- 傳統藍牙耳機（測試用 EDIFIER X200BT）。
- 一台裝了 [Android SDK Platform-Tools](https://developer.android.com/tools/releases/platform-tools)（`adb`）的電腦：Windows、macOS 或 Linux。
- **手機每次重開機後**，都要接電腦執行一次啟動腳本。啟動後就可以拔線。

## 安裝

1. 到 [Releases](../../releases) 下載：
   - `RunMixer-<版本>.apk`：手機 App
   - `RunMixer-tools-<版本>.zip`：背景程式和啟動腳本，解壓縮到電腦上任一資料夾
2. 手機開啟「開發人員選項」→「USB 偵錯」，接上電腦並允許偵錯。
3. 安裝 App：`adb install RunMixer-<版本>.apk`（或把 APK 傳到手機上點開安裝）。
4. 啟動背景程式（在解壓縮的資料夾裡執行）：
   - Windows（PowerShell）：`.\start.ps1`
     - 如果出現「無法載入，因為這個系統上已停用指令碼執行」：改用 `powershell -ExecutionPolicy Bypass -File .\start.ps1`
   - macOS／Linux：`sh start.sh`
   - 最後一行出現「背景程式啟動…」就成功了。
5. 打開「跑步混音」App：
   - 按「選擇耳機」選你的耳機（或用「自動」）。
   - 打開「跑步模式」，狀態變成「● 轉送中」。
   - 照常播音樂、加入 Discord 通話。

## 使用時要知道的事

- **跑步模式開著時，耳機麥克風不能用**，你的聲音一律用手機麥克風。關掉跑步模式就恢復正常。
- 聲音比平常多經過一次轉送，會有一點延遲（數十毫秒）。
- 一般電話（電信通話）沒有測試過，建議接電話前先關掉跑步模式。
- 所有處理都在手機上，不會上傳任何聲音。App 的「網路」權限只用來連手機自己的背景程式（127.0.0.1）。

## 風險與還原

- 背景程式用 `adb shell` 的系統權限執行。它只做兩件事：攔截並轉送聲音、切換所選耳機的「通話」連線政策。
- **關掉跑步模式**：停止轉送，並把耳機的通話功能打開。
- **背景程式意外結束**（例如重開機）：系統會自動撤銷聲音攔截。耳機的通話功能可能停在「關」，下次執行啟動腳本時會自動恢復。
- **手動恢復耳機通話功能**（把 `X200BT` 換成你的耳機名稱）：
  ```
  adb shell CLASSPATH=/data/local/tmp/hfptool.dex app_process / HfpTool on X200BT
  ```
  或在手機藍牙設定裡取消配對再重新配對。
- 移除：解除安裝 App；重開機後背景程式就不會再執行。可另外刪掉手機上的 `/data/local/tmp/hfptool.dex`、`mix.conf`、`mix.log`。

## 原始碼

| 資料夾 | 內容 |
|---|---|
| [`android-tools/`](android-tools) | 背景程式（`Daemon`、`Mixer`、`HfpTool`）和啟動腳本。另有試過但會出問題的做法，詳見該資料夾的 README |
| [`android-app/`](android-app) | 「跑步混音」控制 App |
| [`AudioRouteProbe/`](AudioRouteProbe) | iOS 的研究用 App（見下方） |

### 自己編譯

- 背景程式：Windows 上執行 `android-tools\build.ps1`。需要 Android SDK（platform android-37、build-tools 36）和 JDK 17 以上，編好會推到手機。
- App：`gradle -p android-app assembleDebug`（Gradle 8.10、AGP 8.7）。GitHub Actions 也會自動編譯。

## iOS 呢？

做不到。`AudioRouteProbe/` 是在 iPhone 14 Pro（iOS 27）上做實驗用的 App，結論是：

- Discord 通話中，其他 App 請求音訊工作階段都會被拒絕（錯誤 `!pri`），拿不回 A2DP。
- 在自己 App 裡內嵌 Discord 網頁也不行：WebKit 會在另一個行程裡強制切到 HFP。

iOS 沒有關掉耳機 HFP 或攔截其他 App 聲音的方法，所以只有 Android 版。

## 授權

[GPL-3.0](LICENSE)
