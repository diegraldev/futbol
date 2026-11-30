# Investigación detrás de MIPtv Max

Todo verificado el 30-nov-2026 con fuentes primarias (GitHub raw, APIs, APKs descomprimidos).

## Hallazgos clave

1. **El stick**: AFTMM / Fire OS 6.7.1.1 = Android 7.1 / API 25, **armeabi-v7a (32-bit)**, 1.5 GB RAM (~540 MB libres reales). Media3 ≥1.9 y Kodi 19+ quedan fuera.
2. **La fuente estable**: `https://iptv.org.ua/iptv/sport.m3u` — 549 canales, 473 vivos, 72 premium con segmentos `.ts` descargados y verificados (DAZN, ESPN, beIN, Sky, Fox). Token fijo `0C0BB8C458E3`, sin captcha.
3. **Las webs tipo Fútbol Libre**: scraping en cadena (RSC de Next.js + Base64), no usan `00x00.es`. DLHD/DaddyLive: API con token TTL 120 s + Cloudflare Turnstile + segmentos `TIKTIKPX` (PNG con gzip → TS).
4. **Resolver on-device**: `Mikelee8810/livetv-android` (MIT, minSdk 24, 1.84 MB, sin `.so`) hace watch.php → iframe → token → unwrap → NanoHTTPD `127.0.0.1:48913`. PLAYER 1/3/7 fuera por Turnstile; 2/4/5/6 funcionan.
5. **Reproductor**: Media3 ExoPlayer **1.8.1** es la última versión que corre en API 25. Rescate: libmpv 1.1.0 (ya probado en AFTMM por `plezy`).
6. **Servidor local**: NanoHTTPD 2.3.1 (51 KB) con `INTERNET`, puerto ≥1024, foreground service + wakelock. Fire TV siempre enchufado → no entra en Doze.
7. **Scraper on-device**: se reimplementa en Kotlin/Java con OkHttp 3.12.13 + regex + Base64, sin Node/Rhino. MIPtv Max lo incluye en `core/scraper/StreamResolver.java`.

## Límites

- Turnstile on-device no es fiable en Fire OS 6 → PLAYER 1 descartado.
- Hora pico: CDNs tardan 5-11 s por segmento de 6 s → prefetch con hedging lo mitiga.
- TiviMate no puede leer `127.0.0.1` de otra app → MIPtv Max sirve en `0.0.0.0:48913` y se usa la IP LAN.

## Fuentes

- https://github.com/Mikelee8810/livetv-android
- https://github.com/Lunatic16/daddylive-stream-resolver
- https://github.com/JoseVale99/futlive
- https://github.com/silentm4gician/fltv-scraper
- https://github.com/4gray/iptvnator (tv-shell)
- https://github.com/NanoHttpd/nanohttpd
- https://developer.amazon.com/docs/fire-tv/faq-general.html
- https://developer.android.com/media/media3/exoplayer/migration-guide
