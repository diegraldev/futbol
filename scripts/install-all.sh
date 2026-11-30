#!/usr/bin/env bash
# MIPtv Max - instalación completa en el Fire Stick (todo se ejecuta desde el PC por ADB)
# Uso: TV_HOST=192.168.1.40 ./scripts/install-all.sh
set -euo pipefail

TV_HOST="${TV_HOST:?Pon TV_HOST=IP del stick}"
ADB="adb -s ${TV_HOST}:5555"

echo "== 1. Conectar =="
adb connect "${TV_HOST}:5555" >/dev/null
$ADB get-state

echo "== 2. Verificar modelo =="
MODEL=$($ADB shell getprop ro.product.model | tr -d '\r')
SDK=$($ADB shell getprop ro.build.version.sdk | tr -d '\r')
echo "Modelo=$MODEL SDK=$SDK"
[ "$MODEL" = "AFTMM" ] && [ "$SDK" = "25" ] || echo "AVISO: dispositivo inesperado"

echo "== 3. Instalar TiviMate FREE =="
if [ -f apk/tivimate.apk ]; then
  $ADB install -r apk/tivimate.apk
else
  echo "AVISO: apk/tivimate.apk no está en el repo; se instalará desde Downloader (código 272483) en la TV."
fi

echo "== 4. Instalar MIPtv Max =="
$ADB install -r apk/miptv-max-release.apk

echo "== 5. Instalar livetv-android (resolver on-device) =="
$ADB install -r apk/livetv-android.apk

echo "== 6. Subir M3U curado y script de运维 =="
$ADB push m3u/sports-core.m3u /sdcard/Download/sports-core.m3u
$ADB push m3u/tivimate-dlhd.m3u /sdcard/Download/tivimate-dlhd.m3u

echo "== 7. Optimización RAM (sin tocar la app de Live TV del sistema) =="
$ADB shell settings put global standard_background_process_limit 1

echo "== 8. Abrir MIPtv Max =="
$ADB shell am start -n tv.miptv.max/.ui.MainActivity

echo "LISTO. MIPtv Max abierto en la TV."
