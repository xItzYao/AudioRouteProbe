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
