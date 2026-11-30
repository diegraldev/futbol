package tv.miptv.max.core.scraper;

import android.util.Base64;
import android.util.Log;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import tv.miptv.max.core.net.Http;

/**
 * Resolves the real .m3u8 stream hidden behind a match page.
 *
 * <p>The algorithm, in order:</p>
 * <ol>
 *   <li>GET the match page HTML.</li>
 *   <li>Collect every iframe URL and every inline &lt;script&gt; block.</li>
 *   <li>Mine those texts (and the HTML itself) for .m3u8 URLs, base64 blobs,
 *       iframe sources and React / Next.js RSC push payloads, recursively up
 *       to depth 3.</li>
 *   <li>Decode base64 blobs (including double base64), unescape RSC strings,
 *       resolve relative URLs against the page URL, and keep anything that
 *       looks like an HLS manifest or segment.</li>
 * </ol>
 */
public final class StreamResolver {

    private static final String TAG = "StreamResolver";

    private static final int MAX_DEPTH = 3;
    private static final int MAX_TEXT_LENGTH = 400000;

    public static final Pattern M3U8 = Pattern.compile(
            "(?:https?:)?//[^\\s\"'<>\\\\]+?\\.m3u8[^\\s\"'<>\\\\]*");

    public static final Pattern B64CALL = Pattern.compile(
            "(?:atob|decode|b64decode)\\s*\\(\\s*['\"]([A-Za-z0-9+/=]{16,})['\"]\\s*\\)");

    public static final Pattern B64LONG = Pattern.compile("[A-Za-z0-9+/]{40,}={0,2}");

    public static final Pattern IFRAME = Pattern.compile(
            "<iframe[^>]+src=['\"]([^'\"]+)['\"]", Pattern.CASE_INSENSITIVE);

    public static final Pattern SCRIPT = Pattern.compile(
            "<script[^>]*>(.*?)</script>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    public static final Pattern RSC_PUSH = Pattern.compile(
            "self\\.__next_f\\.push\\(\\[1,\\s*\"((?:[^\"\\\\]|\\\\.)*)\"\\)");

    private static final Pattern TS_URL = Pattern.compile(
            "(?:https?:)?//[^\\s\"'<>\\\\]+?\\.ts[^\\s\"'<>\\\\]*");

    private StreamResolver() {
    }

    /** A resolved playable URL plus the Referer needed to play it. */
    public static final class Result {
        public final String url;
        public final String referer;

        public Result(String url, String referer) {
            this.url = url;
            this.referer = referer;
        }

        @Override
        public String toString() {
            return url;
        }
    }

    /** Resolve streams from a match page URL (uses the page itself as Referer). */
    public static List<Result> resolve(String matchPageUrl) throws IOException {
        String html = Http.get().get(matchPageUrl, null);
        return resolveHtml(html, matchPageUrl);
    }

    /**
     * FLUJO REAL verificado (30-nov-2026):
     * 1) GET /match/<slug> → extraer data-source IDs (excluye server-1 = DRM).
     * 2) GET /api/direct-playback.php?type=event&slug=<slug>&source=<id>
     *    → JSON {success, url} donde url es librefutboltv.sx/eventos.html?r=<base64>
     * 3) decodificar base64 → URL del proveedor (streamtp99a.sbs / la18hd.su / streamxhd1).
     * 4) GET proveedor → regex del .m3u8 final.
     * Devuelve la PRIMERA fuente que dé un manifiesto válido, o null.
     */
    public static Result resolveForMatch(String slug) {
        if (slug == null || slug.isEmpty()) return null;
        String page = "https://futbol-libre.app/match/" + slug;
        try {
            String html = Http.get().get(page, null);
            if (html == null) return null;
            Matcher sm = Pattern.compile(
                    "data-source=\\\"(\\d+)\\\"[^>]*data-provider=\\\"([^\\\"]+)\\\"")
                    .matcher(html);
            List<String> ids = new ArrayList<>();
            while (sm.find()) {
                if (!"server-1".equals(sm.group(2))) ids.add(sm.group(1));
            }
            Log.d(TAG, "Fuentes para " + slug + ": " + ids.size());

            for (String id : ids) {
                try {
                    String apiUrl = "https://futbol-libre.app/api/direct-playback.php"
                            + "?type=event&slug=" + encode(slug) + "&source=" + encode(id);
                    String body = Http.get().get(apiUrl, page);
                    Log.d(TAG, "API " + id + " -> " + (body == null ? "null" : body.substring(0, Math.min(120, body.length()))));
                    if (body == null || !body.contains("\"success\":true")) continue;
                    Matcher um = Pattern.compile("\\\"url\\\"\\s*:\\s*\\\"([^\\\"]+)\\\"").matcher(body);
                    if (!um.find()) continue;
                    String iframe = um.group(1).replace("\\/", "/").replace("&amp;", "&");
                    String provider = decodeB64Param(iframe);
                    if (provider == null) provider = iframe;
                    Log.d(TAG, "Proveedor: " + provider);

                    String phtml = Http.get().get(provider, "https://futbol-libre.app/");
                    if (phtml == null) continue;
                    Matcher mm = M3U8.matcher(phtml);
                    if (mm.find()) {
                        String m3u8 = decodeEntities(mm.group());
                        Log.d(TAG, "M3U8 final: " + m3u8);
                        return new Result(m3u8, "https://futbol-libre.app/");
                    }
                } catch (Exception e) {
                    Log.w(TAG, "Fuente " + id + " falló: " + e.getMessage());
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "resolveForMatch falló: " + e.getMessage());
        }
        return null;
    }

    private static String decodeB64Param(String url) {
        try {
            int r = url.indexOf("?r=");
            if (r < 0) return null;
            String val = url.substring(r + 3);
            int amp = val.indexOf('&');
            if (amp > 0) val = val.substring(0, amp);
            byte[] bytes = Base64.decode(val, Base64.DEFAULT);
            String decoded = new String(bytes, "UTF-8");
            return decoded.startsWith("http") ? decoded : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static String encode(String s) {
        try { return java.net.URLEncoder.encode(s, "UTF-8"); }
        catch (Exception e) { return s; }
    }

    /** Resolve streams from already-downloaded HTML. */
    public static List<Result> resolveHtml(String html, String pageUrl) {
        Set<String> found = new LinkedHashSet<>();
        if (html == null || html.isEmpty()) {
            return toResults(found, pageUrl);
        }

        // 1. Direct mining of the page itself.
        mine(html, pageUrl, 0, found);

        // 2. Inline scripts.
        Matcher scripts = SCRIPT.matcher(html);
        while (scripts.find()) {
            String script = scripts.group(1);
            if (script != null && script.length() <= MAX_TEXT_LENGTH) {
                mine(script, pageUrl, 0, found);
            }
        }

        // 3. Follow iframes (one level of GET, then mine their content).
        Matcher frames = IFRAME.matcher(html);
        List<String> frameUrls = new ArrayList<>();
        while (frames.find()) {
            String absolute = resolveUrl(pageUrl, decodeEntities(frames.group(1)));
            if (absolute != null) {
                frameUrls.add(absolute);
            }
        }
        for (String frameUrl : frameUrls) {
            try {
                String frameHtml = Http.get().get(frameUrl, pageUrl);
                if (frameHtml != null && frameHtml.length() <= MAX_TEXT_LENGTH) {
                    mine(frameHtml, frameUrl, 0, found);
                    Matcher innerScripts = SCRIPT.matcher(frameHtml);
                    while (innerScripts.find()) {
                        String script = innerScripts.group(1);
                        if (script != null && script.length() <= MAX_TEXT_LENGTH) {
                            mine(script, frameUrl, 0, found);
                        }
                    }
                }
            } catch (Exception e) {
                Log.d(TAG, "Iframe no accesible: " + frameUrl + " -> " + e.getMessage());
            }
        }

        return toResults(found, pageUrl);
    }

    /**
     * Recursively mine a text blob. Depth is capped at 3 and oversized blobs
     * are ignored to avoid runaway regex work.
     */
    private static void mine(String text, String baseUrl, int depth, Set<String> found) {
        if (text == null || text.isEmpty() || depth > MAX_DEPTH
                || text.length() > MAX_TEXT_LENGTH) {
            return;
        }

        collect(M3U8, text, baseUrl, found);
        collect(TS_URL, text, baseUrl, found);

        // RSC push payloads: unescape \" and \\uXXXX then re-mine.
        Matcher rsc = RSC_PUSH.matcher(text);
        while (rsc.find()) {
            String unescaped = unescape(rsc.group(1));
            if (unescaped.length() <= MAX_TEXT_LENGTH) {
                collect(M3U8, unescaped, baseUrl, found);
                mine(unescaped, baseUrl, depth + 1, found);
            }
        }

        // Explicit base64 decode calls.
        Matcher call = B64CALL.matcher(text);
        while (call.find()) {
            decodeAndMine(call.group(1), baseUrl, depth + 1, found);
        }

        // Long base64-looking strings (double base64 is handled by recursion).
        Matcher longB64 = B64LONG.matcher(text);
        while (longB64.find()) {
            decodeAndMine(longB64.group(), baseUrl, depth + 1, found);
        }
    }

    private static void decodeAndMine(String encoded, String baseUrl, int depth,
                                      Set<String> found) {
        if (depth > MAX_DEPTH || encoded == null || encoded.length() < 16) {
            return;
        }
        String decoded = decodeBase64(encoded);
        if (decoded == null || decoded.isEmpty()) {
            return;
        }
        // Some sites wrap the URL in base64 twice.
        if (B64LONG.matcher(decoded).matches()) {
            String second = decodeBase64(decoded);
            if (second != null && !second.isEmpty()) {
                decoded = second;
            }
        }
        collect(M3U8, decoded, baseUrl, found);
        collect(TS_URL, decoded, baseUrl, found);
        if (decoded.length() <= MAX_TEXT_LENGTH) {
            mine(decoded, baseUrl, depth + 1, found);
        }
    }

    private static void collect(Pattern pattern, String text, String baseUrl,
                                Set<String> found) {
        Matcher matcher = pattern.matcher(text);
        while (matcher.find()) {
            String candidate = decodeEntities(matcher.group());
            String absolute = resolveUrl(baseUrl, candidate);
            if (absolute == null) {
                continue;
            }
            String lower = absolute.toLowerCase();
            if (lower.contains(".m3u8") || lower.contains(".ts")) {
                found.add(absolute);
                Log.d(TAG, "Stream encontrado: " + absolute);
            }
        }
    }

    private static String decodeBase64(String value) {
        try {
            String padded = value;
            int rem = padded.length() % 4;
            if (rem == 2) padded += "==";
            else if (rem == 3) padded += "=";
            byte[] bytes = Base64.decode(padded, Base64.DEFAULT);
            return new String(bytes, "UTF-8");
        } catch (Exception e) {
            return null;
        }
    }

    private static String unescape(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\\' && i + 1 < value.length()) {
                char next = value.charAt(i + 1);
                switch (next) {
                    case 'n': sb.append('\n'); i++; break;
                    case 'r': sb.append('\r'); i++; break;
                    case 't': sb.append('\t'); i++; break;
                    case '"': sb.append('"'); i++; break;
                    case '\\': sb.append('\\'); i++; break;
                    case '/': sb.append('/'); i++; break;
                    case 'u':
                        if (i + 5 < value.length()) {
                            try {
                                int code = Integer.parseInt(value.substring(i + 2, i + 6), 16);
                                sb.append((char) code);
                                i += 5;
                                break;
                            } catch (NumberFormatException ignored) {
                                // fall through and keep the backslash
                            }
                        }
                        sb.append(c);
                        break;
                    default: sb.append(c); break;
                }
            } else {
                sb.append(c);
            }
        }
        return decodeEntities(sb.toString());
    }

    private static String decodeEntities(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("&amp;", "&")
                .replace("\\u0026", "&")
                .replace("\\/", "/")
                .replace("&#39;", "'")
                .replace("&quot;", "\"");
    }

    private static String resolveUrl(String base, String candidate) {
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

    private static List<Result> toResults(Set<String> urls, String referer) {
        // Los segmentos .ts sueltos son inútiles para HlsMediaSource y suelen
        // aparecer ANTES que el manifest en el HTML. Los manifest van primero.
        List<Result> manifests = new ArrayList<>();
        List<Result> segments = new ArrayList<>();
        for (String url : urls) {
            String path = url.toLowerCase();
            int q = path.indexOf('?');
            if (q > 0) path = path.substring(0, q);
            Result r = new Result(url, referer);
            if (path.endsWith(".m3u8")) manifests.add(r);
            else segments.add(r);
        }
        manifests.addAll(segments);
        return manifests;
    }
}
