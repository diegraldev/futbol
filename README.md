# MIPtv Max 🏆

> La mejor app de IPTV gratis creada para **Amazon Fire TV Stick 4K 1ª gen** (AFTMM, Fire OS 6.7.1.1, Android 7.1 / API 25, 1.5 GB RAM, armeabi-v7a).
> 100% **on-device**: sin VPS, sin home server, sin depender del PC.

## Qué es

Una app Java puro (sin Kotlin, sin Compose) que corre **dentro del stick** y:

1. **Scrapea partidos** de fuentes tipo Fútbol Libre / DLHD / StreamEast (multi-fuente con fallback).
2. **Resuelve el stream** on-device: iframes → Base64/RSC → `.m3u8` + Referer.
3. **Reproduce** con Media3 ExoPlayer 1.8.1 (última versión que corre en API 25).
4. **Exporta M3U** para TiviMate con `group-title="SPORTS ★"`.
5. **Sirve un proxy HLS local** (NanoHTTPD en `0.0.0.0:48913`) con inyección de headers para que TiviMate/VLC puedan usar los streams efímeros.

## Estado del proyecto

- [x] Investigación extrema completada (3 reportes + servidor local)
- [x] APK oficial de TiviMate 5.3.3 descargado y verificado (`apk/tivimate.apk`)
- [x] M3U curado de 12 canales premium (`m3u/sports-core.m3u`)
- [x] M3U puente para TiviMate → resolver local (`m3u/tivimate-dlhd.m3u`)
- [x] Scripts de instalación y verificación (`scripts/`)
- [x] App Java compilada y firmada (`apk/miptv-max-release.apk`, 5.2 MB)
- [x] Fuentes de scraping actualizadas a las vivas el 30-nov-2026:
  `futbol-libre.app` (agenda real + API de playback), `rojadirecta.st`,
  `tvrojadirecta.info`, `pirlotv.la`, `alangulotv.cx`. Las antiguas
  (`pelotalibres.net`, `futbollibre.kim`, `futbol-libres.su`, `futbollibrex.net`)
  están incautadas/muertas y se descartaron.
- [ ] Instalación en TV (mañana, cuando ADB responda)

## Stack completo (lo que se mete en la TV)

| Capa | Componente | Estado |
|---|---|---|
| Base | dumbtv home + wallpaper + DNS filter + 32 paquetes off | ✅ ya instalado |
| Entretenimiento | XtraPlus (Twitch), SmartTube, AirPlay server | ✅ ya instalado |
| IPTV principal | TiviMate FREE + `iptv.org.ua/iptv/sport.m3u` + EPG `iptvx.one` | listo para instalar |
| IPTV dios | **MIPtv Max** (scraper + resolver + reproductor + proxy local) | en código |
| Resolver extra | `Mikelee8810/livetv-android` v4.6.0 (899 canales 24/7) | listo para instalar |

## Arreglos tras revisión independiente (nov 2026)

- ✅ **Resolver prioriza `.m3u8` sobre segmentos `.ts`** (bug que hacía que el player eligiera un segmento de 6 s).
- ✅ **Failover automático**: `Player.Listener.onPlayerError` salta al siguiente candidato.
- ✅ **SSRF cerrado**: allowlist de hosts en el proxy (`allowed()`).
- ✅ **Sin conflicto de puertos**: MIPtv Max usa **48914** (livetv-android usa 48913).
- ✅ **Dependencias limpias**: Glide y `media3-datasource-okhttp` eliminados, OkHttp 3.12.13 forzado (evita colisión 3 vs 4 en API 25).
- ✅ **R8 activado**: APK de 5.2 MB → **2.5 MB** (menos presión sobre 540 MB libres).
- ✅ `allowBackup=false`, sin `READ_EXTERNAL_STORAGE`, M3U exportado con IP real y títulos sanitizados.
- ✅ Scripts arreglados (`mkdir -p logs`, TiviMate opcional, no se toca la app de Live TV del sistema).

## Límites duros (confirmados)

- PLAYER 1/3/7 de DLHD (dembed) fuera por Cloudflare Turnstile → funcionan 2/4/5/6.
- Hora pico: CDNs tardan 5-11 s por segmento → prefetch con hedging lo mitiga.
- Kodi 2026 addons no funcionan (requieren Python 3 / Kodi 19+; tope del stick: 18.9).
- Xtream "gratis" y catálogos embebidos: muertos o piden login.
- TiviMate no puede usar `127.0.0.1` de otra app → se usa `0.0.0.0` + IP LAN.

## Compilación

```bash
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/android-sdk
./gradlew clean :app:assembleRelease
# APK: app/build/outputs/apk/release/app-armeabi-v7a-release.apk
```

## Instalación (cuando la TV responda)

```bash
TV_HOST=192.168.1.40 ./scripts/install-all.sh
TV_HOST=192.168.1.40 ./scripts/verify-tv.sh
```

## Repositorio

Privado: https://github.com/diegraldev/miptv-max
