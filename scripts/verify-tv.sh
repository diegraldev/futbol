#!/usr/bin/env bash
# Verificación post-instalación: capturas y estado
TV_HOST="${TV_HOST:?Pon TV_HOST=IP del stick}"
ADB="adb -s ${TV_HOST}:5555"
set -euo pipefail

mkdir -p logs
adb connect "${TV_HOST}:5555" >/dev/null
echo "== HOME =="
$ADB shell 'dumpsys activity activities | grep -i mResumedActivity'

echo "== RAM =="
$ADB shell 'cat /proc/meminfo | grep -E "MemTotal|MemAvailable"'

echo "== apps instaladas =="
$ADB shell 'pm list packages -3 | grep -E "miptv|tivimate|livetv|dumbtv|airplay|smarttube|xtratv"'

echo "== DNS filter =="
$ADB shell 'dumpsys activity services dnsfilter.android | grep -i ServiceRecord | head -2'

echo "== captura =="
$ADB shell screencap -p /sdcard/miptv-final.png
$ADB pull /sdcard/miptv-final.png logs/miptv-final.png >/dev/null
echo "Captura: logs/miptv-final.png"
