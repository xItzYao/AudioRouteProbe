# 啟動（或重新啟動）手機上的背景程式。手機接著電腦、已開 USB 偵錯時執行。
# 手機重開機後要再執行一次；之後用「跑步混音」App 開關、調音量。
#
#   .\start.ps1                 自動使用開啟跑步模式時連著的藍牙耳機
#   .\start.ps1 -Headset X200   只用名稱含「X200」的耳機
param([string]$Headset = '')
$ErrorActionPreference = 'Stop'

$adb = (Get-Command adb -ErrorAction SilentlyContinue).Source
if (-not $adb) { $adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" }
if (-not (Test-Path $adb)) {
    throw '找不到 adb：請安裝 Android SDK Platform-Tools，並把它加到 PATH'
}

# 發行版：hfptool.dex 跟這個腳本放在一起；開發時由 build.ps1 推上去
$dex = Join-Path $PSScriptRoot 'hfptool.dex'
if (Test-Path $dex) { & $adb push $dex /data/local/tmp/hfptool.dex | Out-Null }

# 停掉舊的（用它自己的 PID：pkill -f 會連下指令的 shell 一起殺掉）
$old = & $adb shell "ps -A -o PID,ARGS" | Select-String 'HfpTool (daemon|mix)' |
    ForEach-Object { ($_ -split '\s+' | Where-Object { $_ })[0] }
foreach ($p in $old) { & $adb shell "kill $p" }
Start-Sleep -Seconds 1

$arg = if ($Headset) { "'" + ($Headset -replace "'", '') + "'" } else { '' }
& $adb shell "CLASSPATH=/data/local/tmp/hfptool.dex setsid nohup app_process / HfpTool daemon $arg > /data/local/tmp/mix.log 2>&1 < /dev/null &"
Start-Sleep -Seconds 3
& $adb shell "cat /data/local/tmp/mix.log"
