package tv.miptv.max.server;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.Log;

import androidx.annotation.Nullable;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import fi.iki.elonen.NanoHTTPD;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import tv.miptv.max.R;
import tv.miptv.max.core.model.Match;
import tv.miptv.max.core.scraper.AgendaScraper;
import tv.miptv.max.core.scraper.StreamResolver;
import tv.miptv.max.core.storage.MatchStore;
import tv.miptv.max.ui.MainActivity;

/**
 * LAN HLS proxy for TiviMate. Binds to 0.0.0.0:48913 so other devices on the
 * network can reach http://&lt;fire-tv-ip&gt;:48913/playlist.m3u8.
 *
 * <p>Routes:</p>
 * <ul>
 *   <li>/health — simple "ok"</li>
 *   <li>/playlist.m3u8 — dynamic M3U with every cached match</li>
 *   <li>/live/manifest.m3u8?id=&amp;url=&amp;referer= — rewrite upstream manifest</li>
 *   <li>/live/resource?url=&amp;referer= — stream-through with injected headers</li>
 * </ul>
 */
public class HlsProxyService extends Service {

    private static final String TAG = "HlsProxyService";
    // 48913 lo usa livetv-android; usamos 48914 para no colisionar si coexisten.
    private static final int PORT = 48914;

    /** Solo hosts de fuentes conocidas: evita que el stick sea un proxy SSRF abierto. */
    private static final String[] ALLOWED_HOSTS = {
            "futbol-libre.app", "librefutboltv.sx", "la18hd.su", "streamxhd.click",
            "rojadirecta.st", "rojadirectago.city", "tvrojadirecta.info",
            "pirlotv.la", "alangulotv.cx", "thedaddy.li", "daddylive.li",
            "iptv.org.ua", "00x00.es", "iptvx.one", "github.io", "githubusercontent.com"
    };

    private static boolean allowed(String url) {
        try {
            String host = new URI(url).getHost();
            if (host == null) return false;
            host = host.toLowerCase();
            for (String a : ALLOWED_HOSTS) {
                if (host.equals(a) || host.endsWith("." + a)) return true;
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    private ProxyServer server;
    private PowerManager.WakeLock wakeLock;

    @Override
    public void onCreate() {
        super.onCreate();
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm != null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "miptvmax:proxy");
            wakeLock.acquire();
        }
        startForeground(1, buildNotification());

        try {
            server = new ProxyServer(PORT);
            server.start();
            Log.i(TAG, "Proxy escuchando en 0.0.0.0:" + PORT);
        } catch (IOException e) {
            Log.e(TAG, "No se pudo iniciar el proxy: " + e.getMessage());
        }
    }

    private Notification buildNotification() {
        // API 25: no notification channels needed.
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this)
                .setSmallIcon(R.drawable.ic_stat_proxy)
                .setContentTitle(getString(R.string.proxy_notif_title))
                .setContentText(getString(R.string.proxy_notif_text, String.valueOf(PORT)))
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        if (server != null) {
            server.stop();
            server = null;
        }
        if (wakeLock != null && wakeLock.isHeld()) {
            wakeLock.release();
            wakeLock = null;
        }
        super.onDestroy();
    }

    /** NanoHTTPD implementation. */
    private class ProxyServer extends NanoHTTPD {

        private final OkHttpClient client = new OkHttpClient.Builder().build();

        ProxyServer(int port) throws IOException {
            super("0.0.0.0", port);
        }

        @Override
        public Response serve(IHTTPSession session) {
            String path = session.getUri();
            Map<String, String> params = session.getParms();
            try {
                if ("/health".equals(path)) {
                    return newFixedLengthResponse(Response.Status.OK, "text/plain", "ok");
                }
                if ("/playlist.m3u8".equals(path)) {
                    return servePlaylist(session.getHeaders().get("host"));
                }
                if ("/live/manifest.m3u8".equals(path)) {
                    return serveManifest(params);
                }
                if ("/live/resource".equals(path)) {
                    return serveResource(params);
                }
                return newFixedLengthResponse(Response.Status.NOT_FOUND,
                        "text/plain", "Not found");
            } catch (Exception e) {
                Log.e(TAG, "Error sirviendo " + path + ": " + e.getMessage());
                return newFixedLengthResponse(Response.Status.INTERNAL_ERROR,
                        "text/plain", "Proxy error: " + e.getMessage());
            }
        }

        /** Build an M3U where every channel points back to our manifest route. */
        private Response servePlaylist(String hostHeader) {
            List<Match> matches = MatchStore.load(getContextSafe());
            if (matches == null || matches.isEmpty()) {
                matches = AgendaScraper.scrapeAll();
                if (!matches.isEmpty()) {
                    MatchStore.save(getContextSafe(), matches);
                }
            }
            final List<Match> finalMatches = matches;

            StringBuilder sb = new StringBuilder("#EXTM3U\n");
            for (Match match : finalMatches) {
                String name = match.getTitle().replace(",", " ").replace("\n", " ");
                String group = match.getLiga().isEmpty() ? "SPORTS ★" : match.getLiga();
                String logo = "";
                sb.append("#EXTINF:-1 tvg-id=\"").append(match.getId())
                        .append("\" tvg-name=\"").append(escapeAttr(name))
                        .append("\" tvg-logo=\"").append(escapeAttr(logo))
                        .append("\" group-title=\"").append(escapeAttr(group))
                        .append("\",").append(name).append('\n');
                String base = "http://" + (hostHeader == null ? "127.0.0.1:48914" : hostHeader);
                sb.append(base).append("/live/manifest.m3u8?id=")
                        .append(enc(match.getId()))
                        .append("&url=").append(enc(match.getUrl()))
                        .append("&referer=").append(enc(match.getUrl()))
                        .append('\n');
            }
            return newFixedLengthResponse(Response.Status.OK,
                    "application/vnd.apple.mpegurl", sb.toString());
        }

        /** Download an upstream manifest and rewrite URLs to /live/resource. */
        private Response serveManifest(Map<String, String> params) throws IOException {
            String url = firstNonEmpty(params.get("url"), params.get("src"));
            String referer = firstNonEmpty(params.get("referer"), url);
            if (url == null) {
                return newFixedLengthResponse(Response.Status.BAD_REQUEST,
                        "text/plain", "Falta url");
            }
            if (!allowed(url)) {
                return newFixedLengthResponse(Response.Status.FORBIDDEN,
                        "text/plain", "Host no permitido");
            }

            String manifest = HttpGet.get(url, referer, client);
            String base = baseOf(url);

            // If the given URL is a match page rather than a manifest, resolve it.
            if (!manifest.contains("#EXTM3U") || manifest.length() > 2000000) {
                List<StreamResolver.Result> streams;
                try {
                    streams = StreamResolver.resolveHtml(manifest, url);
                } catch (Exception e) {
                    streams = null;
                }
                if (streams == null || streams.isEmpty()) {
                    return newFixedLengthResponse(Response.Status.NOT_FOUND,
                            "text/plain", "No se encontró manifest");
                }
                String manifestUrl = streams.get(0).url;
                String manifestRef = streams.get(0).referer;
                manifest = HttpGet.get(manifestUrl, manifestRef, client);
                base = baseOf(manifestUrl);
                referer = manifestRef;
            }

            String rewritten = rewriteManifest(manifest, base, referer);
            return newFixedLengthResponse(Response.Status.OK,
                    "application/vnd.apple.mpegurl", rewritten);
        }

        /** Rewrite every absolute/relative media URL through our resource route. */
        private String rewriteManifest(String manifest, String base, String referer) {
            String[] lines = manifest.split("\\r?\\n");
            StringBuilder out = new StringBuilder();
            for (String line : lines) {
                String trimmed = line.trim();
                if (trimmed.isEmpty()) {
                    out.append(line).append('\n');
                    continue;
                }
                if (trimmed.startsWith("#")) {
                    // Rewrite URI= attributes inside #EXT-X-KEY / #EXT-X-MAP.
                    String rewrittenAttr = rewriteUriAttribute(line, base, referer);
                    out.append(rewrittenAttr).append('\n');
                    continue;
                }
                String absolute = resolve(base, trimmed);
                if (absolute != null) {
                    out.append("/live/resource?url=").append(enc(absolute))
                            .append("&referer=").append(enc(referer)).append('\n');
                } else {
                    out.append(line).append('\n');
                }
            }
            return out.toString();
        }

        private String rewriteUriAttribute(String line, String base, String referer) {
            int idx = line.indexOf("URI=\"");
            if (idx < 0) {
                return line;
            }
            int start = idx + 5;
            int end = line.indexOf('"', start);
            if (end < 0) {
                return line;
            }
            String value = line.substring(start, end);
            String absolute = resolve(base, value);
            if (absolute == null) {
                return line;
            }
            return line.substring(0, start)
                    + "/live/resource?url=" + enc(absolute)
                    + "&referer=" + enc(referer)
                    + line.substring(end);
        }

        /**
         * Stream the upstream response straight to NanoHTTPD without loading
         * the whole segment into the heap.
         */
        private Response serveResource(Map<String, String> params) throws IOException {
            String url = firstNonEmpty(params.get("url"), params.get("src"));
            String referer = firstNonEmpty(params.get("referer"), "");
            if (url == null) {
                return newFixedLengthResponse(Response.Status.BAD_REQUEST,
                        "text/plain", "Falta url");
            }
            if (!allowed(url)) {
                return newFixedLengthResponse(Response.Status.FORBIDDEN,
                        "text/plain", "Host no permitido");
            }
            Request.Builder builder = new Request.Builder()
                    .url(url)
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
                            + "AppleWebKit/537.36 (KHTML, like Gecko) "
                            + "Chrome/120.0.0.0 Safari/537.36")
                    .header("Accept", "*/*");
            if (!referer.isEmpty()) {
                builder.header("Referer", referer);
            }
            okhttp3.Response upstream = client.newCall(builder.build()).execute();
            if (!upstream.isSuccessful()) {
                int code = upstream.code();
                upstream.close();
                return newFixedLengthResponse(Response.Status.NOT_FOUND,
                        "text/plain", "Upstream HTTP " + code);
            }
            ResponseBody body = upstream.body();
            if (body == null) {
                upstream.close();
                return newFixedLengthResponse(Response.Status.NOT_FOUND,
                        "text/plain", "Cuerpo vacío");
            }
            final okhttp3.Response upstreamRef = upstream;
            InputStream stream = new InputStream() {
                private final InputStream delegate = body.byteStream();

                @Override
                public int read() throws IOException {
                    return delegate.read();
                }

                @Override
                public int read(byte[] b, int off, int len) throws IOException {
                    return delegate.read(b, off, len);
                }

                @Override
                public void close() throws IOException {
                    try {
                        delegate.close();
                    } finally {
                        upstreamRef.close();
                    }
                }
            };
            String contentType = body.contentType() == null
                    ? guessContentType(url) : body.contentType().toString();
            return newChunkedResponse(Response.Status.OK, contentType, stream);
        }

        private Context getContextSafe() {
            return HlsProxyService.this;
        }
    }

    /** Tiny blocking HTTP helper for the proxy thread. */
    private static final class HttpGet {
        static String get(String url, String referer, OkHttpClient client) throws IOException {
            Request.Builder b = new Request.Builder()
                    .url(url)
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
                            + "AppleWebKit/537.36 (KHTML, like Gecko) "
                            + "Chrome/120.0.0.0 Safari/537.36");
            if (referer != null && !referer.isEmpty()) {
                b.header("Referer", referer);
            }
            Response response = client.newCall(b.build()).execute();
            try {
                if (!response.isSuccessful()) {
                    throw new IOException("HTTP " + response.code());
                }
                ResponseBody body = response.body();
                if (body == null) {
                    throw new IOException("Empty body");
                }
                return body.string();
            } finally {
                response.close();
            }
        }
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (Exception e) {
            return s == null ? "" : s;
        }
    }

    private static String escapeAttr(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("\"", "&quot;");
    }

    private static String firstNonEmpty(String a, String b) {
        if (a != null && !a.isEmpty()) return a;
        if (b != null && !b.isEmpty()) return b;
        return null;
    }

    private static String baseOf(String url) {
        int slash = url.lastIndexOf('/');
        if (slash < 0) return url;
        return url.substring(0, slash + 1);
    }

    private static String resolve(String base, String ref) {
        if (ref == null || ref.isEmpty()) return null;
        String value = ref.trim();
        if (value.startsWith("//")) value = "https:" + value;
        try {
            URI uri = new URI(value);
            if (uri.isAbsolute()) return value;
            return new URI(base).resolve(value).toString();
        } catch (URISyntaxException e) {
            return null;
        }
    }

    private static String guessContentType(String url) {
        String lower = url.toLowerCase();
        if (lower.contains(".ts") || lower.contains(".m4s")) return "video/mp2t";
        if (lower.contains(".m3u8")) return "application/vnd.apple.mpegurl";
        if (lower.contains(".mp4")) return "video/mp4";
        return "application/octet-stream";
    }
}
