# ⚽ Futbol

Fútbol en vivo, con **dos clientes sobre la misma agenda**: una app Android para el
**Amazon Fire TV Stick 4K** y una **web** que corre en cualquier navegador y se
despliega en **Vercel** (sin PC encendido, sin servidor propio).

**Web en producción** (el dominio conserva el nombre anterior): <https://mi-futbol-tv.vercel.app>

| Agenda (web) | Móvil |
|---|---|
| ![Agenda web](docs/screenshots/web-desktop.png) | ![Agenda móvil](docs/screenshots/web-mobile.png) |

| Hoy, por competiciones | Canales 24/7 |
|---|---|
| ![Vista de hoy](docs/screenshots/web-today.png) | ![Canales](docs/screenshots/web-channels.png) |

## Qué hace

- **Agenda diaria** de ayer, hoy y mañana, en **hora de Ecuador (UTC-5)**.
- **Escudos reales offline** (565 equipos) y **emblemas de competición** (21 ligas).
- **Filtro por competición**, búsqueda, **favoritos**, vista "solo con fuentes" y
  cambio entre hora de Ecuador y hora local.
- **Badge EN VIVO** con el minuto, cuenta atrás y pestaña "En Vivo" que solo cuenta
  partidos reproducibles.
- **Reproductor HLS** en el navegador (hls.js) con **failover entre fuentes**,
  selección de espejo, **proxy firmado** cuando la señal no acepta CORS/Referer,
  picture-in-picture, pantalla completa, atajos de teclado y wake lock.
- **Canales 24/7** curados (ESPN, DSports, TyC, Win Sports, Fox Sports, DAZN…).
- Enlaces profundos (`/?m=<id>`), PWA instalable y caché de estáticos.

## Repositorio

```
.
├── android/            # App Android / Fire TV (Gradle, Java 8)
│   ├── app/            # Código + assets (escudos, layouts)
│   ├── apk/            # APK firmado para instalar
│   ├── scripts/        # Instalación y verificación por ADB
│   ├── keystore/       # Firma (repo privado)
│   └── gradlew
├── web/                # Cliente web (Next.js 16 + React 19 + Tailwind 4)
│   ├── src/app/        # Páginas y API routes
│   ├── src/components/ # UI (agenda, tarjetas, reproductor)
│   ├── src/lib/        # Fuentes, catálogo, resolver HLS, proxy
│   └── public/         # Escudos, emblemas, iconos, service worker
├── docs/               # Arquitectura, despliegue, firma, investigación
└── README.md
```

Las dos apps comparten los **mismos datos y la misma lógica de negocio**, portada
de Java a TypeScript: catálogo curado de competiciones, horas de Ecuador,
deduplicación difusa de partidos, verificación con ESPN y resolución de espejos.

## Web (Vercel)

Requisitos: **Node 20.9+**.

```bash
cd web
npm install
npm run dev          # http://localhost:3000
npm run typecheck
npm run build
```

### Desplegar en Vercel

Futbol ya está desplegado en <https://mi-futbol-tv.vercel.app> (el dominio conserva
el nombre anterior). Para tu propio proyecto:

1. Importa el repositorio en Vercel y define **Root Directory = `web`**.
2. Framework: **Next.js** (detectado automáticamente).
3. Variable opcional `HLS_SECRET` (secreto para firmar el proxy). Si no se define,
   se usa un valor por defecto; en producción conviene fijarlo.
4. Despliega. No hace falta base de datos ni servidor: las API routes resuelven la
   agenda y las señales en el edge/serverless, y el navegador reproduce el HLS.

Guía completa (CLI, dominios, protección de despliegues, diagnóstico):
[`docs/DEPLOY_VERCEL.md`](docs/DEPLOY_VERCEL.md). Arquitectura web:
[`docs/WEB.md`](docs/WEB.md).

### API

| Ruta | Qué hace |
|---|---|
| `GET /api/agenda` | Agenda de 3 días (diario JSON + Streamx + ESPN), deduplicada y verificada |
| `GET /api/channels` | Catálogo de canales 24/7 |
| `GET/POST /api/stream` | Resuelve los proveedores de un partido o canal a manifiestos `.m3u8` |
| `GET /api/hls` | Proxy HLS firmado (manifiestos reescritos + segmentos) como fallback |

## Android / Fire TV

Dispositivo objetivo: **AFTMM (Fire OS 6.7.1.1 = Android 7.1 / API 25)**, ABI
`armeabi-v7a`, 1.5 GB de RAM, sin root.

```bash
cd android
export JAVA_HOME=/ruta/a/jdk17
export ANDROID_HOME=/ruta/a/android-sdk
./gradlew :app:assembleRelease

adb connect <IP_DEL_FIRE_TV>:5555
adb install -r apk/miptv-max-release.apk
adb shell am start -n tv.miptv.max/.ui.MainActivity
```

Reglas de la app Android (API 25, Java 8, sin Kotlin/Compose/Glide, Media3 1.8.1)
y detalles de reproducción en [`AGENTS.md`](AGENTS.md) y
[`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md).

## Fuentes y reproducción

1. **Diario JSON** (`api.wqxag.com/diaries.json`): partidos con embeds de proveedor
   (`?r=<base64>` → p. ej. `tvf90.com/1.php?stream=disney7`). Es la fuente jugable.
2. **Streamx** (`streamxhd1.com/eventos.json`): servidores por evento.
3. **ESPN scoreboard**: calendario completo de ayer/hoy/mañana y hora oficial. No
   trae streams, pero evita que la agenda quede vacía y corrige partidos ya jugados.

Para reproducir, el servidor abre la página del proveedor, sigue sus iframes y
extrae el `.m3u8` (incluido el ofuscador de `streamxhd1`). Los CDN verificados
responden con `Access-Control-Allow-Origin: *`, así que el navegador reproduce
directo; si una señal exige Referer o no manda CORS, entra el **proxy firmado**.

## Estado

- ✅ Agenda multi-fuente, catálogo curado, escudos y emblemas offline, hora ECU.
- ✅ Web completa (agenda, canales, reproductor, failover, proxy) desplegada en Vercel.
- ✅ Android v2.4 con reproducción on-device y proxy local.
- ⏳ Recordatorios push/PWA con la pestaña abierta (los favoritos ya persisten).
- ⏳ Exportar M3U desde la web (sigue disponible en Android).

## Documentación

| Archivo | Contenido |
|---|---|
| [`AGENTS.md`](AGENTS.md) | Contexto y reglas para agentes (ambos clientes) |
| [`docs/WEB.md`](docs/WEB.md) | Arquitectura y API del cliente web |
| [`docs/DEPLOY_VERCEL.md`](docs/DEPLOY_VERCEL.md) | Despliegue, dominio y diagnóstico |
| [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) | Componentes Android y flujo de datos |
| [`docs/RESEARCH.md`](docs/RESEARCH.md) | Fuentes y hallazgos verificados |
| [`docs/SOURCES_DEEP_RESEARCH.md`](docs/SOURCES_DEEP_RESEARCH.md) | Investigación profunda de proveedores |
| [`docs/SIGNING.md`](docs/SIGNING.md) | Firma del APK |

Los datos, escudos y señales pertenecen a sus respectivos titulares. Uso personal.
