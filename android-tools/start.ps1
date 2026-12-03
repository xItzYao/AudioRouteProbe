# 啟動（或重新啟動）Pixel 上的背景程式。手機接著電腦、已開 USB 偵錯時執行。
# 重開機後要再執行一次；之後用「跑步混音」App 開關、調音量。
$ErrorActionPreference = 'Stop'
$adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"

# 停掉舊的（用自己的 PID，不要 pkill -f：會連下指令的 shell 一起殺掉）
$old = & $adb shell "ps -A -o PID,ARGS" | Select-String 'HfpTool (daemon|mix)' | ForEach-Object { ($_ -split '\s+' | Where-Object { $_ })[0] }
foreach ($p in $old) { & $adb shell "kill $p" }
Start-Sleep -Seconds 1

& $adb shell "CLASSPATH=/data/local/tmp/hfptool.dex setsid nohup app_process / HfpTool daemon > /data/local/tmp/mix.log 2>&1 < /dev/null &"
Start-Sleep -Seconds 3
& $adb shell "cat /data/local/tmp/mix.log"
