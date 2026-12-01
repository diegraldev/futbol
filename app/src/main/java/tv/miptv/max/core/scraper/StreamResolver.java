package tv.miptv.max.core.scraper;

import android.util.Base64;
import android.util.Log;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import tv.miptv.max.core.net.Http;

/**
 * Resolves the real .m3u8 stream hidden behind a match page.
 *
 * <p>Flujo real verificado (30-nov-2026, docs/SOURCES_DEEP_RESEARCH.md):</p>
 * <ol>
 *   <li>GET {@code /match/<slug>} y extraer {@code data-source} / {@code data-provider}.
 *       Ya NO se descarta {@code server-1}: es {@code tvf90.com} (HLS en texto plano
 *       tras un salto de iframe {@code 1.php -> /5.php}).</li>
 *   <li>GET {@code /api/direct-playback.php?type=event&slug=<slug>&source=<id>}
 *       → JSON con {@code url} = embed del proveedor ({@code ?r=<base64>}).</li>
 *   <li>Decodificar base64 → URL del proveedor.</li>
 *   <li>GET proveedor (UA Googlebot para {@code la18hd.su}) → extraer el .m3u8.</li>
 *   <li>Clasificar con {@link Http#probeM3u8Quality(String, String)} y ordenar:
 *       señales vivas primero, placeholders estáticos después.</li>
 * </ol>
 */
public final class StreamResolver {

    private static final String TAG = "StreamResolver";

    private static final int MAX_DEPTH = 3;
    private static final int MAX_TEXT_LENGTH = 400000;

    private static final String FL_BASE = "https://futbol-libre.app";
    private static final String FL_REFERER = "https://futbol-libre.app/";

    /**
     * {@code la18hd.su} responde 403 al UA de navegador y 200 con el manifiesto
     * cuando se presenta como Googlebot (§2.6 del informe).
     */
    static final String GOOGLEBOT_UA =
            "Mozilla/5.0 (compatible; Googlebot/2.1; +http://www.google.com/bot.html)";

    private static final String PROVIDER_STREAMTP = "https://streamtp99a.sbs/global1.php?stream=";
    private static final String PROVIDER_TVF90 = "https://tvf90.com/1.php?stream=";
    private static final String PROVIDER_LA18 = "https://la18hd.su/vivo/canales.php?stream=";
    private static final String PROVIDER_STREAMX = "https://streamxhd1.com/live1.php?stream=";

    // Resolución en paralelo de las fuentes de un partido.
    private static final int MAX_PARALLEL = 4;
    private static final long SOURCE_TIMEOUT_MS = 22000L;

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

    /** Botón de fuente en la página del partido. */
    private static final Pattern SOURCE_TAG = Pattern.compile(
            "data-source=[\"'](\\d+)[\"'][^>]*data-provider=[\"']([^\"']+)[\"']",
            Pattern.CASE_INSENSITIVE);

    /** Nombre visible del canal dentro del botón de fuente. */
    private static final Pattern SMALL_TAG = Pattern.compile(
            "<small[^>]*>([\\s\\S]{0,80}?)</small>", Pattern.CASE_INSENSITIVE);

    /** Nombre del canal en la píldora de la página del partido. */
    private static final Pattern CHANNEL_SPAN = Pattern.compile(
            "<span[^>]*class=[\"'][^\"']*source-channel[^\"']*[\"'][^>]*>([\\s\\S]{0,60}?)</span>",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern TITLE_ATTR = Pattern.compile(
            "title=[\"']([^\"']{1,80})[\"']", Pattern.CASE_INSENSITIVE);

    private static final Pattern URL_FIELD = Pattern.compile("\"url\"\\s*:\\s*\"([^\"]+)\"");

    private static final Pattern GENERIC_LABEL =
            Pattern.compile("(?i)^fuente(\\s*\\d+)?$|^server.*$");

    private static final Pattern AT_OB = Pattern.compile(
            "atob\\s*\\(\\s*['\"]([A-Za-z0-9+/=\\s]{16,})['\"]\\s*\\)");

    /** {@code var k=KiEDA()+WtjBt();} — la clave es la SUMA de funciones (§2.4). */
    private static final Pattern K_EXPR = Pattern.compile(
            "\\b(?:var|let|const)\\s+k\\s*=\\s*([^;]{1,200}?);");

    /** {@code var k=78060;} — variante con literal. */
    private static final Pattern K_LITERAL = Pattern.compile(
            "\\b(?:var|let|const)\\s+k\\s*=\\s*(\\d{1,9})\\s*;");

    /** {@code lE=[[0,"bkF953886ZV"],[1,"bmg953898Ow"], ...]} */
    private static final Pattern B64_PAIR = Pattern.compile(
            "\\[\\s*(\\d+)\\s*,\\s*[\"']([A-Za-z0-9+/=]{8,})[\"']\\s*\\]");

    /** {@code function KiEDA(){return 78060;}} */
    private static final Pattern FN_RETURN = Pattern.compile(
            "function\\s+([A-Za-z_$][\\w$]*)\\s*\\(\\s*\\)\\s*\\{\\s*return\\s+(\\d{1,9})\\s*;?\\s*\\}");

    private static final Pattern IDENT_CALL = Pattern.compile("([A-Za-z_$][\\w$]*)\\s*\\(\\s*\\)");

    private static final Pattern DIGIT_BLOB = Pattern.compile(
            "\\d{1,3}(?:\\D{1,3}\\d{1,3}){20,}");

    private static final Pattern DIGITS = Pattern.compile("\\d+");

    private static final Pattern HTML_TAG = Pattern.compile("<[^>]*>");
    private static final Pattern WS = Pattern.compile("\\s+");

    private static final Pattern TS_URL = Pattern.compile(
            "(?:https?:)?//[^\\s\"'<>\\\\]+?\\.ts[^\\s\"'<>\\\\]*");

    private StreamResolver() {
    }

    /** Una URL reproducible, el Referer necesario, su etiqueta y su calidad. */
    public static final class Result {
        public final String url;
        public final String referer;
        public final String label;
        /** true si {@link #quality} > 0 (compatibilidad con el resto de la app). */
        public final boolean verified;
        /** 0 = muerto/inválido, 1 = estático/placeholder, 2 = señal viva. */
        public final int quality;

        public Result(String url, String referer) {
            this(url, referer, "Fuente", false, 0);
        }

        public Result(String url, String referer, String label, boolean verified) {
            this(url, referer, label, verified, verified ? 2 : 0);
        }

        public Result(String url, String referer, String label, boolean verified, int quality) {
            this.url = url;
            this.referer = referer;
            this.label = label == null || label.isEmpty() ? "Fuente" : label;
            this.verified = verified;
            this.quality = quality;
        }

        @Override
        public String toString() {
            return url;
        }
    }

    private static final class SourceRef {
        final String id;
        final String provider;
        final String label;

        SourceRef(String id, String provider, String label) {
            this.id = id;
            this.provider = provider;
            this.label = label;
        }
    }

    // ------------------------------------------------------------------
    // API pública
    // ------------------------------------------------------------------

    /** Resolve streams from a match page URL (uses the page itself as Referer). */
    public static List<Result> resolve(String matchPageUrl) throws IOException {
        String html = Http.get().get(matchPageUrl, null);
        return resolveHtml(html, matchPageUrl);
    }

    /**
     * Resuelve TODAS las fuentes de un partido en paralelo (máx. 4 hilos) y
     * devuelve los manifiestos ordenados: verificados primero, conservando el
     * orden de las fuentes y sin URLs repetidas.
     *
     * <p>Desde el 1-dic-2026 la agenda entrega directamente URLs de proveedor
     * ({@code https://tvf90.com/1.php?stream=tudn}, ya decodificadas del embed
     * {@code ?r=<base64>} de {@code api.wqxag.com}). Si el enlace no es una
     * página de partido de futbol-libre, se resuelve como proveedor y se prueban
     * los espejos del mismo canal.</p>
     */
    public static List<Result> resolveAllForMatch(String matchUrlOrSlug) {
        if (isProviderPage(matchUrlOrSlug)) {
            return resolveProviderAll(matchUrlOrSlug);
        }
        List<Result> results = new ArrayList<>();
        String slug = extractSlug(matchUrlOrSlug);
        if (slug.isEmpty()) {
            return results;
        }
        String page = FL_BASE + "/match/" + slug;

        String html;
        try {
            html = Http.get().get(page, null);
        } catch (Exception e) {
            Log.w(TAG, "No se pudo abrir el partido " + slug + ": " + e.getMessage());
            return results;
        }
        if (html == null || html.isEmpty()) {
            return results;
        }

        List<SourceRef> sources = parseSources(html);
        Log.d(TAG, "Fuentes para " + slug + ": " + sources.size());
        if (sources.isEmpty()) {
            return results;
        }

        final String matchSlug = slug;
        final String refererPage = page;
        int threads = Math.max(1, Math.min(MAX_PARALLEL, sources.size()));
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<List<Result>>> futures = new ArrayList<>(sources.size());
            for (final SourceRef ref : sources) {
                futures.add(pool.submit(new Callable<List<Result>>() {
                    @Override
                    public List<Result> call() {
                        return resolveSource(matchSlug, refererPage, ref);
                    }
                }));
            }

            long deadline = System.currentTimeMillis() + SOURCE_TIMEOUT_MS;
            for (Future<List<Result>> future : futures) {
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0) {
                    future.cancel(true);
                    continue;
                }
                try {
                    List<Result> partial = future.get(remaining, TimeUnit.MILLISECONDS);
                    if (partial != null) results.addAll(partial);
                } catch (TimeoutException e) {
                    future.cancel(true);
                    Log.w(TAG, "Fuente de " + slug + " sin respuesta a tiempo");
                } catch (InterruptedException e) {
                    future.cancel(true);
                    Thread.currentThread().interrupt();
                    break;
                } catch (ExecutionException e) {
                    Log.w(TAG, "Fuente de " + slug + " falló: " + e.getMessage());
                }
            }
        } finally {
            pool.shutdownNow();
        }
        return orderResults(results);
    }

    /** Compatibilidad: primera fuente resuelta (verificada si existe). */
    public static Result resolveForMatch(String slug) {
        List<Result> all = resolveAllForMatch(slug);
        return all.isEmpty() ? null : all.get(0);
    }

    /**
     * ¿El enlace es ya la página de un proveedor (y no una ficha de partido de
     * futbol-libre)? Sirve para decidir el flujo sin intentar abrir un
     * {@code /match/<slug>} que hoy no existe.
     */
    private static boolean isProviderPage(String url) {
        if (url == null) return false;
        String value = url.trim().toLowerCase(Locale.US);
        if (!value.startsWith("http")) return false;
        return !value.contains("futbol-libre") && !value.contains("/match/");
    }

    /**
     * Resuelve un enlace de proveedor ({@code ?stream=<slug>}) y, si la señal
     * no aparece, prueba el mismo canal en los demás espejos conocidos
     * (streamtp99a, tvf90, la18hd, streamxhd1). Los espejos comparten el slug,
     * así que un canal caído en un host suele responder en otro.
     */
    public static List<Result> resolveProviderAll(String providerEntry) {
        List<Result> results = new ArrayList<>();
        String provider = stripLabel(providerEntry);
        if (provider.isEmpty()) {
            return results;
        }
        String label = labelOfEntry(providerEntry);
        String slug = queryParam(provider, "stream");

        results.addAll(probeProvider(provider, deriveLabel(label, provider)));

        if (slug != null && !slug.isEmpty()) {
            String[] bases = {PROVIDER_STREAMTP, PROVIDER_TVF90, PROVIDER_LA18, PROVIDER_STREAMX};
            for (String base : bases) {
                String candidate = base + encode(providerSlug(slug, base));
                if (candidate.equalsIgnoreCase(provider)) continue;
                if (bestQuality(results) >= 2 && results.size() >= 2) break;
                results.addAll(probeProvider(candidate, deriveLabel(label, candidate)));
            }
        }
        return orderResults(results);
    }

    /** {@code "https://host/x?stream=y|ESPN MX"} -> {@code "https://host/x?stream=y"}. */
    private static String stripLabel(String entry) {
        if (entry == null) return "";
        int bar = entry.indexOf('|');
        return (bar < 0 ? entry : entry.substring(0, bar)).trim();
    }

    /** Etiqueta visible del canal en una entrada {@code url|Nombre} (o ""). */
    private static String labelOfEntry(String entry) {
        if (entry == null) return "";
        int bar = entry.indexOf('|');
        return bar < 0 ? "" : entry.substring(bar + 1).trim();
    }

    /**
     * Resuelve un canal 24/7 probando, por orden: la URL explícita del canal, el
     * proveedor rápido {@code streamtp99a.sbs}, {@code tvf90.com} (server-1, el
     * que más canales ofrece) y {@code la18hd.su} con UA de Googlebot. Si todos
     * fallan, cae a la API de canales de futbol-libre.app (server 1/3/4).
     * Devuelve los manifiestos ordenados por calidad.
     */
    public static List<Result> resolveChannel(String channelSlug, String providerUrl) {
        List<Result> results = new ArrayList<>();
        String slug = channelSlug == null ? "" : channelSlug.trim();
        String explicit = providerUrl == null ? "" : providerUrl.trim();
        if (slug.isEmpty() && explicit.isEmpty()) {
            return results;
        }

        // Si ya nos dan un manifiesto directo, no hay nada que scrapear.
        if (isManifest(explicit)) {
            int quality = Http.get().probeM3u8Quality(explicit, FL_REFERER);
            results.add(new Result(explicit, FL_REFERER, deriveLabel("", explicit),
                    quality > 0, quality));
            return results;
        }

        Set<String> candidates = new LinkedHashSet<>();
        if (!explicit.isEmpty()) {
            candidates.add(explicit);
        }
        if (!slug.isEmpty()) {
            candidates.add(PROVIDER_STREAMTP + encode(providerSlug(slug, PROVIDER_STREAMTP)));
            candidates.add(PROVIDER_TVF90 + encode(providerSlug(slug, PROVIDER_TVF90)));
            candidates.add(PROVIDER_LA18 + encode(providerSlug(slug, PROVIDER_LA18)));
        }

        for (String provider : candidates) {
            List<Result> partial = probeProvider(provider, deriveLabel("", provider));
            results.addAll(partial);
            // Señal viva encontrada: no seguimos gastando red.
            if (bestQuality(partial) >= 2) {
                return orderResults(results);
            }
        }

        // Último recurso: la API de canales, que entrega un embed (?r=<base64>).
        if (!slug.isEmpty()) {
            int[] servers = {1, 3, 4}; // orden de disponibilidad medido (§3.1)
            for (int server : servers) {
                String embed = resolveChannelEmbed(slug, server);
                if (embed == null) {
                    continue;
                }
                List<Result> partial = probeProvider(embed, deriveLabel("", embed));
                results.addAll(partial);
                if (bestQuality(partial) >= 2) {
                    break;
                }
            }
        }
        return orderResults(results);
    }

    private static int bestQuality(List<Result> results) {
        int best = 0;
        if (results == null) return best;
        for (Result r : results) {
            if (r != null && r.quality > best) best = r.quality;
        }
        return best;
    }

    /**
     * Alias de slug por proveedor (§3.1): solo {@code espn}, {@code espn2},
     * {@code espn3} y {@code espn4} divergen; el resto son idénticos.
     * Un slug equivocado reproduce el feed regional equivocado ("wrong channel").
     */
    private static String providerSlug(String channelSlug, String providerUrl) {
        String s = channelSlug == null ? "" : channelSlug.trim().toLowerCase(Locale.US);
        boolean tvf90 = providerUrl != null && providerUrl.contains("tvf90");
        if (tvf90) {
            if (s.equals("espn")) return "espn_usa";
            if (s.equals("espn2")) return "espn2_usa";
            if (s.equals("espn3")) return "espn3mx";
            if (s.equals("espn4")) return "espn4mx";
            if (s.equals("m_laliga") || s.equals("movistar-laliga")) return "movistar";
            if (s.equals("fox2ar")) return "foxsports2_usa";
            return s;
        }
        if (providerUrl != null && providerUrl.contains("la18hd")) {
            if (s.equals("espn")) return "espn_usa";
            if (s.equals("espn2")) return "espn2";
            if (s.equals("espn3")) return "espn3";
            if (s.equals("espn4")) return "espn4mx";
            return s;
        }
        return s; // streamtp99a: usa el slug tal cual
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

    // ------------------------------------------------------------------
    // Resolución de fuentes de un partido
    // ------------------------------------------------------------------

    private static List<SourceRef> parseSources(String html) {
        List<SourceRef> sources = new ArrayList<>();
        Matcher sm = SOURCE_TAG.matcher(html);
        int index = 0;
        while (sm.find()) {
            index++;
            String id = sm.group(1);
            String provider = sm.group(2);
            // server-1 ya NO se descarta: hoy es tvf90.com y sirve HLS real.
            // El filtro DRM se aplica más tarde, sobre la URL resuelta (/drm/).
            // La ventana de la etiqueta empieza tras el '>' que cierra la etiqueta
            // de apertura, para no capturar atributos como aria-label.
            int tagEnd = html.indexOf('>', sm.end());
            int from = sm.end();
            if (tagEnd >= 0 && tagEnd - sm.end() < 200) {
                from = tagEnd + 1;
            }
            String label = extractLabel(html, sm.start(), from);
            if (label.isEmpty()) {
                label = "Fuente " + index;
            }
            sources.add(new SourceRef(id, provider == null ? "" : provider, label));
        }
        return sources;
    }

    /**
     * Etiqueta visible del botón de fuente. Orden: {@code <small>} (tarjetas de
     * la agenda), {@code source-channel} (píldoras del partido), atributo
     * {@code title} ("Fuente 1 · Disney13") y, por último, el texto suelto.
     */
    private static String extractLabel(String html, int tagStart, int contentStart) {
        if (html == null || contentStart < 0 || contentStart > html.length()) {
            return "";
        }
        int end = Math.min(html.length(), contentStart + 600);
        int next = html.indexOf("data-source=", contentStart);
        if (next > contentStart && next < end) {
            end = next;
        }
        String head = html.substring(Math.max(0, tagStart), contentStart);
        String body = html.substring(contentStart, end);

        Matcher small = SMALL_TAG.matcher(body);
        if (small.find()) {
            String value = cleanLabel(small.group(1));
            if (!value.isEmpty() && !GENERIC_LABEL.matcher(value).matches()) {
                return value;
            }
        }

        Matcher channel = CHANNEL_SPAN.matcher(body);
        if (channel.find()) {
            String value = cleanLabel(channel.group(1));
            if (!value.isEmpty() && !GENERIC_LABEL.matcher(value).matches()) {
                return value;
            }
        }

        Matcher title = TITLE_ATTR.matcher(head);
        if (title.find()) {
            String value = cleanLabel(title.group(1));
            int dot = value.indexOf('·');
            if (dot >= 0) {
                value = value.substring(dot + 1).trim();
            }
            if (!value.isEmpty() && !GENERIC_LABEL.matcher(value).matches()) {
                return value;
            }
        }

        int close = body.indexOf("</");
        String plain = close > 0 ? body.substring(0, close) : body;
        return cleanLabel(plain);
    }

    private static List<Result> resolveSource(String slug, String page, SourceRef ref) {
        List<Result> out = new ArrayList<>();
        try {
            String apiUrl = FL_BASE + "/api/direct-playback.php?type=event&slug="
                    + encode(slug) + "&source=" + encode(ref.id);
            String body = Http.get().getJson(apiUrl, page);
            Log.d(TAG, "API " + ref.id + " -> "
                    + (body == null ? "null" : body.substring(0, Math.min(120, body.length()))));
            if (body == null || !body.contains("\"success\":true")) {
                return out;
            }
            Matcher um = URL_FIELD.matcher(body);
            if (!um.find()) {
                return out;
            }
            String embed = um.group(1).replace("\\/", "/").replace("&amp;", "&");

            String provider = decodeB64Param(embed);
            if (provider == null || provider.isEmpty()) {
                provider = embed;
            }
            if (provider == null || !provider.startsWith("http")) {
                return out;
            }
            Log.d(TAG, "Proveedor: " + provider);

            String label = deriveLabel(ref.label, provider);
            return probeProvider(provider, label);
        } catch (Exception e) {
            Log.w(TAG, "Fuente " + ref.id + " falló: " + e.getMessage());
            return out;
        }
    }

    /** Descarga la página del proveedor, extrae manifiestos y los clasifica. */
    private static List<Result> probeProvider(String provider, String label) {
        List<Result> out = new ArrayList<>();
        if (provider == null || provider.isEmpty()) {
            return out;
        }
        // Bitmovin + DRM: imposible con ExoPlayer 1.8.1 (§2.5).
        if (provider.contains("/drm/")) {
            Log.d(TAG, "Proveedor DRM descartado: " + provider);
            return out;
        }
        String ua = isLa18(provider) ? GOOGLEBOT_UA : Http.DEFAULT_USER_AGENT;
        String referer = originOf(provider);

        if (isManifest(provider)) {
            int quality = Http.get().probeM3u8Quality(provider, referer);
            out.add(new Result(provider, referer, label, quality > 0, quality));
            return out;
        }

        String html;
        try {
            html = Http.get().getWithUserAgent(provider, referer, ua);
        } catch (Exception e) {
            Log.d(TAG, "Proveedor no accesible: " + provider + " -> " + e.getMessage());
            return out;
        }

        // Redirección JS (streamtp-golden1.click -> streamtp99a.sbs, §2.7).
        String redirected = jsRedirect(html, provider);
        if (redirected != null && !redirected.equals(provider)) {
            try {
                html = Http.get().getWithUserAgent(redirected, referer, ua);
                provider = redirected;
            } catch (Exception e) {
                Log.d(TAG, "Redirección JS no accesible: " + redirected);
            }
        }

        List<String> manifests = extractManifests(html, provider);

        // Un salto de iframe: tvf90 1.php -> /5.php?stream=X (HLS en texto plano).
        if (manifests.isEmpty()) {
            manifests = mineIframes(html, provider, referer, ua, 1);
        }

        for (String manifest : manifests) {
            int quality = Http.get().probeM3u8Quality(manifest, referer);
            out.add(new Result(manifest, referer, label, quality > 0, quality));
            Log.d(TAG, "Manifiesto q=" + quality + " " + manifest);
        }
        if (out.isEmpty() && looksDrm(html)) {
            Log.d(TAG, "Página con DRM/DASH sin HLS; se omite: " + provider);
        }
        return out;
    }

    /**
     * Sigue hasta {@code maxHops} iframes del mismo proveedor y devuelve los
     * manifiestos encontrados dentro (tvf90 mete el .m3u8 en /5.php).
     */
    private static List<String> mineIframes(String html, String pageUrl, String referer,
                                            String ua, int maxHops) {
        List<String> result = new ArrayList<>();
        if (html == null || maxHops <= 0) {
            return result;
        }
        Matcher frames = IFRAME.matcher(html);
        List<String> frameUrls = new ArrayList<>();
        while (frames.find()) {
            String absolute = resolveUrl(pageUrl, decodeEntities(frames.group(1)));
            if (absolute != null && !absolute.equals(pageUrl)) {
                frameUrls.add(absolute);
            }
        }
        for (String frameUrl : frameUrls) {
            String frameHtml;
            try {
                frameHtml = Http.get().getWithUserAgent(frameUrl, referer, ua);
            } catch (Exception e) {
                Log.d(TAG, "Iframe no accesible: " + frameUrl + " -> " + e.getMessage());
                continue;
            }
            result.addAll(extractManifests(frameHtml, frameUrl));
            if (result.isEmpty()) {
                result.addAll(mineIframes(frameHtml, frameUrl, referer, ua, maxHops - 1));
            }
            if (!result.isEmpty()) {
                return result;
            }
        }
        return result;
    }

    /** ¿La página carga un reproductor DASH/DRM? (solo para diagnóstico). */
    private static boolean looksDrm(String html) {
        if (html == null) return false;
        String lower = html.toLowerCase(Locale.US);
        return lower.contains("dash.js") || lower.contains("shaka-player")
                || lower.contains("bitmovinplayer") || lower.contains(".mpd");
    }

    /** {@code https://host/path?x} -> {@code https://host/} (Referer de origen). */
    private static String originOf(String url) {
        if (url == null) return FL_REFERER;
        try {
            URI uri = new URI(url);
            if (uri.getScheme() == null || uri.getHost() == null) return FL_REFERER;
            return uri.getScheme() + "://" + uri.getHost() + "/";
        } catch (URISyntaxException e) {
            return FL_REFERER;
        }
    }

    private static boolean isLa18(String providerUrl) {
        return providerUrl != null && providerUrl.toLowerCase(Locale.US).contains("la18hd");
    }

    /**
     * Redirección hecha en JavaScript: {@code const nuevoDominio = "https://…"}
     * + {@code location.replace(nuevoDominio + rutaActual)} (§2.7).
     */
    private static String jsRedirect(String html, String base) {
        if (html == null || html.isEmpty() || html.length() > MAX_TEXT_LENGTH) {
            return null;
        }
        Matcher literal = Pattern.compile(
                "location\\s*\\.\\s*replace\\s*\\(\\s*[\"'](https?://[^\"')]+)")
                .matcher(html);
        if (literal.find()) {
            return literal.group(1);
        }
        Matcher variable = Pattern.compile(
                "(?:const|let|var)\\s+[A-Za-z_$][\\w$]*\\s*=\\s*[\"'](https?://[^\"']+)[\"']")
                .matcher(html);
        String target = null;
        while (variable.find()) {
            String candidate = variable.group(1);
            if (candidate != null && !candidate.equals(base)) {
                target = candidate;
            }
        }
        if (target != null && html.contains("location.replace")) {
            return target;
        }
        return null;
    }

    /**
     * Manifiestos de la página del proveedor:
     * (a) .m3u8 en texto plano, (b) ofuscador streamxhd1,
     * (c) minería genérica de respaldo.
     */
    private static List<String> extractManifests(String html, String providerUrl) {
        LinkedHashSet<String> found = new LinkedHashSet<>();
        if (html == null || html.isEmpty() || html.length() > MAX_TEXT_LENGTH) {
            return new ArrayList<>(found);
        }

        // (a) texto plano
        collectManifests(html, providerUrl, found);

        // (b) streamxhd1: atob -> dígitos -> restar k -> ASCII
        if (found.isEmpty() && isStreamx(providerUrl)) {
            collectStreamx(html, providerUrl, found);
        }

        // (c) minería genérica
        if (found.isEmpty()) {
            LinkedHashSet<String> mined = new LinkedHashSet<>();
            mine(html, providerUrl, 0, mined);
            for (String url : mined) {
                if (isManifest(url)) {
                    found.add(url);
                }
            }
        }
        return new ArrayList<>(found);
    }

    private static void collectManifests(String text, String base, Set<String> out) {
        if (text == null || text.isEmpty()) {
            return;
        }
        Matcher m = M3U8.matcher(text);
        while (m.find()) {
            String absolute = resolveUrl(base, decodeEntities(m.group()));
            if (absolute != null) {
                out.add(absolute);
            }
        }
    }

    private static boolean isStreamx(String providerUrl) {
        return providerUrl != null && providerUrl.toLowerCase(Locale.US).contains("streamxhd");
    }

    /**
     * Desofusca el wrapper de streamxhd1 (§2.4 del informe, verificado en vivo):
     *
     * <pre>
     * var playbackURL="",lE=[],_s="lNX";
     * lE=[[0,"bkF953886ZV"],[1,"bmg953898Ow"], ...];   // ~141 pares
     * var k=KiEDA()+WtjBt();                          // SUMA de funciones
     * lE.forEach(e=&gt;{ playbackURL+=String.fromCharCode(
     *     parseInt(atob(e[1]).replace(/\D/g,''))-k) });
     * </pre>
     *
     * <p>Dos trampas: (1) la página contiene ~850 pares pero solo los ~141 que
     * aparecen antes de {@code var adsPayload} son los del manifiesto; (2) la
     * clave no es un literal sino la suma de los {@code return} de las funciones
     * nombradas en {@code var k=...}. Se prueban todas las claves candidatas y
     * se acepta la primera que produzca una URL con {@code .m3u8}.</p>
     */
    private static void collectStreamx(String html, String base, Set<String> out) {
        if (html == null || html.isEmpty()) {
            return;
        }
        String script = html;
        int ads = script.indexOf("adsPayload");
        if (ads > 0) {
            script = script.substring(0, ads);
        }

        List<int[]> order = new ArrayList<>();
        Map<Integer, String> pairs = new HashMap<>();
        Matcher pair = B64_PAIR.matcher(script);
        int seq = 0;
        while (pair.find()) {
            int index;
            try {
                index = Integer.parseInt(pair.group(1));
            } catch (NumberFormatException e) {
                index = seq;
            }
            if (!pairs.containsKey(Integer.valueOf(index))) {
                pairs.put(Integer.valueOf(index), pair.group(2));
                order.add(new int[]{index, seq});
            }
            seq++;
        }
        if (pairs.isEmpty()) {
            return;
        }
        Collections.sort(order, new Comparator<int[]>() {
            @Override
            public int compare(int[] a, int[] b) {
                if (a[0] != b[0]) return a[0] < b[0] ? -1 : 1;
                return a[1] < b[1] ? -1 : (a[1] == b[1] ? 0 : 1);
            }
        });
        List<String> blobs = new ArrayList<>(order.size());
        for (int[] entry : order) {
            blobs.add(pairs.get(Integer.valueOf(entry[0])));
        }

        Map<String, Integer> functions = new HashMap<>();
        Matcher fn = FN_RETURN.matcher(script);
        while (fn.find()) {
            try {
                functions.put(fn.group(1), Integer.parseInt(fn.group(2)));
            } catch (NumberFormatException ignored) {
                // función no numérica: se ignora
            }
        }

        LinkedHashSet<Integer> keys = new LinkedHashSet<>();
        Matcher expr = K_EXPR.matcher(script);
        while (expr.find()) {
            Integer sum = sumOfFunctions(expr.group(1), functions);
            if (sum != null) {
                keys.add(sum);
            }
        }
        Matcher literal = K_LITERAL.matcher(script);
        while (literal.find()) {
            try {
                keys.add(Integer.parseInt(literal.group(1)));
            } catch (NumberFormatException ignored) {
                // literal demasiado grande: se ignora
            }
        }
        keys.add(0); // último recurso: algunos wrappers no desplazan

        for (Integer k : keys) {
            if (decodeStreamxPairs(blobs, k.intValue(), base, out)) {
                return;
            }
        }

        // Variante sin atob: el blob de dígitos está en crudo.
        Matcher raw = DIGIT_BLOB.matcher(script);
        while (raw.find()) {
            List<Integer> codes = digits(raw.group());
            if (!codes.isEmpty()) {
                for (Integer k : keys) {
                    if (decodeCodes(codes, k.intValue(), base, out)) {
                        return;
                    }
                }
            }
        }
    }

    /** Suma los {@code return} de todas las funciones invocadas en la expresión. */
    private static Integer sumOfFunctions(String expression, Map<String, Integer> functions) {
        Matcher call = IDENT_CALL.matcher(expression == null ? "" : expression);
        int sum = 0;
        int found = 0;
        while (call.find()) {
            Integer value = functions.get(call.group(1));
            if (value == null) {
                return null; // expresión no resoluble: no es una clave válida
            }
            sum += value.intValue();
            found++;
        }
        return found == 0 ? null : Integer.valueOf(sum);
    }

    /**
     * Decodifica la lista ordenada de pares base64 con la clave {@code k}:
     * {@code chr(int(digits(atob(b64))) - k)}.
     */
    private static boolean decodeStreamxPairs(List<String> blobs, int k, String base,
                                              Set<String> out) {
        StringBuilder sb = new StringBuilder(blobs.size());
        for (String blob : blobs) {
            String decoded = decodeBase64(blob.replaceAll("\\s+", ""));
            if (decoded == null || decoded.isEmpty()) {
                continue;
            }
            StringBuilder numbers = new StringBuilder();
            for (int i = 0; i < decoded.length(); i++) {
                char c = decoded.charAt(i);
                if (c >= '0' && c <= '9') {
                    numbers.append(c);
                }
            }
            if (numbers.length() == 0) {
                continue;
            }
            try {
                int code = Integer.parseInt(numbers.toString()) - k;
                if (code > 9 && code < 127) {
                    sb.append((char) code);
                }
            } catch (NumberFormatException ignored) {
                // número enorme: no forma parte de la URL
            }
        }
        String text = sb.toString();
        if (text.contains(".m3u8")) {
            collectManifests(text, base, out);
            return !out.isEmpty();
        }
        return false;
    }

    private static boolean decodeCodes(List<Integer> codes, int k, String base, Set<String> out) {
        StringBuilder sb = new StringBuilder(codes.size());
        for (int code : codes) {
            int c = code - k;
            if (c >= 9 && c <= 126) {
                sb.append((char) c);
            }
        }
        String text = sb.toString();
        if (text.contains(".m3u8")) {
            collectManifests(text, base, out);
            return !out.isEmpty();
        }
        return false;
    }

    private static List<Integer> digits(String text) {
        List<Integer> numbers = new ArrayList<>();
        if (text == null) {
            return numbers;
        }
        Matcher m = DIGITS.matcher(text);
        while (m.find()) {
            try {
                numbers.add(Integer.parseInt(m.group()));
            } catch (NumberFormatException ignored) {
                // número demasiado grande: se ignora
            }
        }
        return numbers;
    }

    // ------------------------------------------------------------------
    // Helpers de etiquetas y orden
    // ------------------------------------------------------------------

    /**
     * Deduplica por URL y ordena por calidad: señales vivas (2) primero, luego
     * placeholders estáticos (1) y al final las no verificadas (0).
     */
    private static List<Result> orderResults(List<Result> input) {
        LinkedHashMap<String, Result> unique = new LinkedHashMap<>();
        for (Result r : input) {
            if (r == null || r.url == null || r.url.isEmpty()) continue;
            Result previous = unique.get(r.url);
            if (previous == null) {
                unique.put(r.url, r);
            } else if (r.quality > previous.quality) {
                // Misma URL desde otra fuente: nos quedamos con la mejor medición.
                unique.put(r.url, r);
            }
        }
        List<Result> ordered = new ArrayList<>(unique.values());
        final List<Result> original = new ArrayList<>(ordered);
        Collections.sort(ordered, new Comparator<Result>() {
            @Override
            public int compare(Result a, Result b) {
                int qa = a.quality;
                int qb = b.quality;
                if (qa != qb) return qb - qa;              // 2 > 1 > 0
                return original.indexOf(a) - original.indexOf(b); // orden estable
            }
        });
        return ordered;
    }

    private static boolean isManifest(String url) {
        if (url == null) return false;
        String path = url.toLowerCase(Locale.US);
        int q = path.indexOf('?');
        if (q >= 0) path = path.substring(0, q);
        return path.endsWith(".m3u8");
    }

    private static String extractSlug(String value) {
        if (value == null) return "";
        String s = value.trim();
        if (s.isEmpty()) return "";
        int query = s.indexOf('?');
        if (query >= 0) s = s.substring(0, query);
        int hash = s.indexOf('#');
        if (hash >= 0) s = s.substring(0, hash);
        if (s.startsWith("http")) {
            int slash = s.lastIndexOf('/');
            if (slash >= 0) s = s.substring(slash + 1);
        }
        return s.trim();
    }

    /** Etiqueta legible: la visible del botón o la derivada de ?stream=<slug>. */
    private static String deriveLabel(String label, String providerUrl) {
        String current = label == null ? "" : label.trim();
        if (!current.isEmpty() && !GENERIC_LABEL.matcher(current).matches()) {
            return current;
        }

        String stream = queryParam(providerUrl, "stream");
        if (stream == null || stream.isEmpty()) {
            return current.isEmpty() ? "Fuente" : current;
        }
        String key = stream.toLowerCase(Locale.US);

        if (key.equals("espn")) return "ESPN";
        if (key.equals("tntar")) return "TNT Sports";
        if (key.equals("winplus")) return "Win Sports+";
        if (key.equals("dsports")) return "DSports";
        if (key.equals("m_laliga") || key.equals("mlaliga")) return "Movistar LaLiga";
        if (key.startsWith("amazon")) return "Prime Video";
        if (key.startsWith("disney")) return suffix("Disney+", stream);
        if (key.startsWith("espn")) return suffix("ESPN", stream);
        if (key.startsWith("dsports")) return suffix("DSports", stream);
        if (key.startsWith("dazn")) return suffix("DAZN", stream);
        if (key.startsWith("tyc")) return "TyC Sports";
        if (key.startsWith("fox") && key.endsWith("ar")) return suffix("Fox Sports", stream);
        return prettify(stream);
    }

    private static String suffix(String base, String stream) {
        String n = firstDigits(stream);
        return n.isEmpty() ? base : base + " " + n;
    }

    private static String firstDigits(String value) {
        Matcher m = DIGITS.matcher(value == null ? "" : value);
        return m.find() ? m.group() : "";
    }

    private static String prettify(String slug) {
        String cleaned = slug.replace('_', ' ').replace('-', ' ').trim();
        String[] parts = WS.split(cleaned);
        StringBuilder sb = new StringBuilder();
        for (String part : parts) {
            if (part.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(Character.toUpperCase(part.charAt(0)));
            if (part.length() > 1) sb.append(part.substring(1));
        }
        return sb.length() == 0 ? "Fuente" : sb.toString();
    }

    private static String queryParam(String url, String name) {
        if (url == null || url.isEmpty()) return null;
        Matcher m = Pattern.compile("[?&]" + Pattern.quote(name) + "=([^&#]+)").matcher(url);
        if (!m.find()) return null;
        try {
            return java.net.URLDecoder.decode(m.group(1), "UTF-8");
        } catch (Exception e) {
            return m.group(1);
        }
    }

    private static String cleanLabel(String raw) {
        if (raw == null) return "";
        String text = HTML_TAG.matcher(raw).replaceAll(" ");
        text = decodeEntities(text).replace("&nbsp;", " ").replace("&amp;", "&");
        text = WS.matcher(text).replaceAll(" ").trim();
        if (text.length() > 40) {
            text = text.substring(0, 40).trim();
        }
        // Las etiquetas puramente numéricas son el id de la fuente, no un canal.
        if (text.isEmpty() || DIGITS.matcher(text).matches()) return "";
        return text;
    }

    // ------------------------------------------------------------------
    // API de canales
    // ------------------------------------------------------------------

    private static String resolveChannelEmbed(String slug, int server) {
        try {
            String api = FL_BASE + "/api/direct-playback.php?type=channel&slug="
                    + encode(slug) + "&server=" + server;
            String body = Http.get().getJson(api, FL_REFERER);
            if (body == null || !body.contains("\"success\":true")) {
                return null;
            }
            Matcher um = URL_FIELD.matcher(body);
            if (!um.find()) {
                return null;
            }
            String embed = um.group(1).replace("\\/", "/").replace("&amp;", "&");
            String provider = decodeB64Param(embed);
            if (provider == null || provider.isEmpty()) {
                provider = embed;
            }
            return provider != null && provider.startsWith("http") ? provider : null;
        } catch (Exception e) {
            Log.d(TAG, "API de canales falló para " + slug + " (server " + server + "): "
                    + e.getMessage());
            return null;
        }
    }

    // ------------------------------------------------------------------
    // Minería genérica (fallback)
    // ------------------------------------------------------------------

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

    private static String encode(String s) {
        try { return java.net.URLEncoder.encode(s, "UTF-8"); }
        catch (Exception e) { return s; }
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
