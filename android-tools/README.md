# HfpTool（Android）

用 adb shell 的權限，關掉／打開某副藍牙耳機的「通話（HFP）」功能，只留下音樂（A2DP）。
等於舊版 Android 藍牙設定頁裡的「電話通話」開關（Android 17 的設定頁已經沒有）。

編譯（Android Studio 的 JDK＋SDK）：javac → d8 成 classes.dex，推到 `/data/local/tmp/hfptool.dex`。

```
adb shell CLASSPATH=/data/local/tmp/hfptool.dex app_process / HfpTool status   # 看目前狀態
adb shell CLASSPATH=/data/local/tmp/hfptool.dex app_process / HfpTool off      # 關掉通話（HFP）
adb shell CLASSPATH=/data/local/tmp/hfptool.dex app_process / HfpTool on       # 打開通話（HFP）
```

第二個參數可以指定耳機名稱關鍵字，預設 `X200BT`。設定會一直保留（重開機也一樣），直到用 `on` 改回來。

## 已測過、不要再試

- **HFP 關掉**：X200BT 只剩 A2DP 時，Discord 通話的聲音會改從手機出來（Android 不讓通話聲音走 A2DP）。
- **把通話策略（STRATEGY_PHONE）的偏好裝置設成 A2DP**（`setPreferredDeviceForStrategy`）：Pixel 7 Pro／Android 17
  會讓 system_server 當掉並重啟（Telecom 的 `CallAudioRouteController.getPreferredDeviceAudioRoute` 遇到 A2DP 會 NullPointerException），
  通話也會中斷。這段程式已經移除。
