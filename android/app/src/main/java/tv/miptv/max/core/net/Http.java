package tv.miptv.max.core.net;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Thin singleton wrapper around OkHttp 3.12.x. All network access in the app
 * goes through here so timeouts and the browser User-Agent stay consistent.
 */
public final class Http {

    public static final String DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";

    private static final Http INSTANCE = new Http();

    private final OkHttpClient client;
    private final OkHttpClient probeClient;

    private Http() {
        client = new OkHttpClient.Builder()
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .writeTimeout(10, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .build();
        // Cliente corto para sondear manifiestos. Comparte el pool de conexiones.
        probeClient = client.newBuilder()
                .connectTimeout(4, TimeUnit.SECONDS)
                .readTimeout(5, TimeUnit.SECONDS)
                .build();
    }

    public static Http get() {
        return INSTANCE;
    }

    /** GET with a browser User-Agent and an optional Referer header. */
    public String get(String url, String referer) throws IOException {
        Request.Builder builder = new Request.Builder()
                .url(url)
                .header("User-Agent", DEFAULT_USER_AGENT)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "es-ES,es;q=0.9,en;q=0.8");

        if (referer != null && !referer.isEmpty()) {
            builder.header("Referer", referer);
        }
        return execute(builder);
    }

    /**
     * GET con User-Agent explícito. Imprescindible para {@code la18hd.su}: con UA
     * de navegador responde 403 y con el UA de Googlebot devuelve 200 con el
     * manifiesto en texto plano (docs/SOURCES_DEEP_RESEARCH.md §2.6).
     */
    public String getWithUserAgent(String url, String referer, String userAgent)
            throws IOException {
        String ua = (userAgent == null || userAgent.trim().isEmpty())
                ? DEFAULT_USER_AGENT : userAgent.trim();
        Request.Builder builder = new Request.Builder()
                .url(url)
                .header("User-Agent", ua)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "es-ES,es;q=0.9,en;q=0.8");
        if (referer != null && !referer.isEmpty()) {
            builder.header("Referer", referer);
        }
        return execute(builder);
    }

    /** GET con arbitrary extra headers (used for HLS manifests/segments). */
    public String getWithHeaders(String url, Map<String, String> headers) throws IOException {
        Request.Builder builder = new Request.Builder()
                .url(url)
                .header("User-Agent", DEFAULT_USER_AGENT);
        if (headers != null) {
            for (Map.Entry<String, String> entry : headers.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    builder.header(entry.getKey(), entry.getValue());
                }
            }
        }
        return execute(builder);
    }

    /** GET pensado para las APIs JSON (direct-playback). */
    public String getJson(String url, String referer) throws IOException {
        Request.Builder builder = new Request.Builder()
                .url(url)
                .header("User-Agent", DEFAULT_USER_AGENT)
                .header("Accept", "application/json")
                .header("Accept-Language", "es-ES,es;q=0.9,en;q=0.8");
        if (referer != null && !referer.isEmpty()) {
            builder.header("Referer", referer);
        }
        return execute(builder);
    }

    /**
     * Comprueba que una URL sirva realmente un manifiesto HLS: HTTP 2xx y que
     * el cuerpo empiece por #EXTM3U. Solo lee ~512 bytes. Nunca lanza.
     */
    public boolean probeM3u8(String url, String referer) {
        return probeM3u8Quality(url, referer) > 0;
    }

    /**
     * Calidad de un manifiesto HLS (docs/SOURCES_DEEP_RESEARCH.md §4.1):
     * <ul>
     *   <li>{@code 0}: muerto o inválido (no 2xx, no empieza por {@code #EXTM3U}
     *       o el primer segmento no responde).</li>
     *   <li>{@code 1}: válido pero parece un bucle estático / bitrate basura
     *       (dos segmentos consecutivos con el MISMO tamaño y &lt; 220 000 B,
     *       la firma del ident fijo de Premiere: 189 504 B).</li>
     *   <li>{@code 2}: señal viva sana (playlist maestra o segmentos variables).</li>
     * </ul>
     * Nunca lanza: cualquier fallo de red se traduce en {@code 0}.
     */
    public int probeM3u8Quality(String url, String referer) {
        if (url == null || url.trim().isEmpty()) {
            return 0;
        }
        String manifestUrl = url.trim();
        Response response = null;
        try {
            response = probeClient.newCall(manifestRequest(manifestUrl, referer)).execute();
            if (!response.isSuccessful()) {
                return 0;
            }
            ResponseBody body = response.body();
            if (body == null) {
                return 0;
            }
            String text = readLimited(body.byteStream(), 65536);
            if (text == null) {
                return 0;
            }
            String trimmed = text.trim();
            if (!trimmed.startsWith("#EXTM3U")) {
                return 0;
            }
            // Playlist maestra: expone BANDWIDTH/RESOLUTION => señal buena.
            if (trimmed.contains("#EXT-X-STREAM-INF")) {
                return 2;
            }
            List<String> segments = segmentUris(trimmed, manifestUrl);
            if (segments.isEmpty()) {
                // Manifiesto válido sin segmentos visibles: no penalizamos.
                return 2;
            }
            long first = segmentSize(segments.get(0), manifestUrl);
            if (first <= 0) {
                // El manifiesto existe pero el primer segmento no: canal muerto.
                return 0;
            }
            if (segments.size() > 1) {
                long second = segmentSize(segments.get(1), manifestUrl);
                if (second > 0 && first == second && first < 220000L) {
                    // Tamaño idéntico y pequeño: bucle estático (ident de canal).
                    return 1;
                }
            }
            return 2;
        } catch (Exception e) {
            return 0;
        } finally {
            if (response != null) {
                response.close();
            }
        }
    }

    private Request manifestRequest(String url, String referer) {
        Request.Builder builder = new Request.Builder()
                .url(url)
                .header("User-Agent", DEFAULT_USER_AGENT)
                .header("Accept", "application/vnd.apple.mpegurl, application/x-mpegURL, */*")
                .header("Accept-Language", "es-ES,es;q=0.9,en;q=0.8");
        if (referer != null && !referer.isEmpty()) {
            builder.header("Referer", referer);
        }
        return builder.build();
    }

    /** URIs de segmento (hasta 2) de una media playlist, resueltas contra ella. */
    private List<String> segmentUris(String playlist, String baseUrl) {
        List<String> out = new ArrayList<String>(2);
        String[] lines = playlist.split("\n");
        for (int i = 0; i < lines.length && out.size() < 2; i++) {
            String line = lines[i].trim();
            if (line.isEmpty() || line.charAt(0) == '#') {
                continue;
            }
            String absolute = resolveUrl(baseUrl, line);
            if (absolute != null) {
                out.add(absolute);
            }
        }
        return out;
    }

    /**
     * Tamaño del segmento sin descargarlo: petición {@code Range: bytes=0-1} y
     * lectura de {@code Content-Range}/{@code Content-Length}. Devuelve 0 si el
     * segmento no responde 2xx.
     */
    private long segmentSize(String segmentUrl, String referer) {
        Response response = null;
        try {
            Request.Builder builder = new Request.Builder()
                    .url(segmentUrl)
                    .header("User-Agent", DEFAULT_USER_AGENT)
                    .header("Range", "bytes=0-1")
                    .header("Accept", "*/*");
            if (referer != null && !referer.isEmpty()) {
                builder.header("Referer", referer);
            }
            response = probeClient.newCall(builder.build()).execute();
            if (!response.isSuccessful()) {
                return 0;
            }
            long total = parseContentRangeTotal(response.header("Content-Range"));
            if (total <= 0) {
                total = response.body() == null ? 0 : response.body().contentLength();
            }
            return total > 0 ? total : 1; // 1 = sirve bytes aunque no diga tamaño
        } catch (Exception e) {
            return 0;
        } finally {
            if (response != null) {
                response.close();
            }
        }
    }

    /** {@code "bytes 0-1/1234567"} -> 1234567. */
    private long parseContentRangeTotal(String value) {
        if (value == null) {
            return -1;
        }
        int slash = value.lastIndexOf('/');
        if (slash < 0 || slash + 1 >= value.length()) {
            return -1;
        }
        try {
            return Long.parseLong(value.substring(slash + 1).trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private String readLimited(InputStream in, int max) throws IOException {
        byte[] buffer = new byte[Math.min(max, 8192)];
        StringBuilder sb = new StringBuilder();
        int total = 0;
        while (total < max) {
            int n = in.read(buffer, 0, Math.min(buffer.length, max - total));
            if (n <= 0) {
                break;
            }
            sb.append(new String(buffer, 0, n, "UTF-8"));
            total += n;
        }
        return sb.toString();
    }

    private String resolveUrl(String base, String candidate) {
        if (candidate == null || candidate.trim().isEmpty()) {
            return null;
        }
        String url = candidate.trim();
        if (url.startsWith("//")) {
            url = "https:" + url;
        }
        try {
            URI uri = new URI(url);
            if (uri.isAbsolute()) {
                return url;
            }
            return new URI(base).resolve(url).toString();
        } catch (URISyntaxException e) {
            return null;
        }
    }

    private String execute(Request.Builder builder) throws IOException {
        Request request = builder.build();
        Response response = client.newCall(request).execute();
        try {
            if (!response.isSuccessful()) {
                throw new IOException("HTTP " + response.code() + " for " + request.url());
            }
            ResponseBody body = response.body();
            if (body == null) {
                throw new IOException("Empty response body for " + request.url());
            }
            return body.string();
        } finally {
            response.close();
        }
    }

    /** Exposes the raw client for callers that need a streaming response. */
    public OkHttpClient client() {
        return client;
    }
}
