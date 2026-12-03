#!/bin/sh
# 啟動（或重新啟動）手機上的背景程式（macOS / Linux）。手機接著電腦、已開 USB 偵錯時執行。
# 手機重開機後要再執行一次；之後用「跑步混音」App 開關、調音量。
#
#   ./start.sh          自動使用開啟跑步模式時連著的藍牙耳機
#   ./start.sh X200     只用名稱含「X200」的耳機
set -e
HEADSET=$(printf '%s' "${1:-}" | tr -d "'")
command -v adb >/dev/null 2>&1 || { echo "找不到 adb：請安裝 Android SDK Platform-Tools" >&2; exit 1; }

DIR=$(cd "$(dirname "$0")" && pwd)
# 發行版：hfptool.dex 跟這個腳本放在一起
[ -f "$DIR/hfptool.dex" ] && adb push "$DIR/hfptool.dex" /data/local/tmp/hfptool.dex >/dev/null

# 停掉舊的（用它自己的 PID：pkill -f 會連下指令的 shell 一起殺掉）
for p in $(adb shell "ps -A -o PID,ARGS" | grep -E 'HfpTool (daemon|mix)' | awk '{print $1}'); do
    adb shell "kill $p"
done
sleep 1

ARG=""
[ -n "$HEADSET" ] && ARG="'$HEADSET'"
adb shell "CLASSPATH=/data/local/tmp/hfptool.dex setsid nohup app_process / HfpTool daemon $ARG > /data/local/tmp/mix.log 2>&1 < /dev/null &"
sleep 3
adb shell "cat /data/local/tmp/mix.log"
