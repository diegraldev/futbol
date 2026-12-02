package tv.miptv.max.core.scraper;

import android.util.Base64;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import tv.miptv.max.core.model.Match;
import tv.miptv.max.core.net.Http;
import tv.miptv.max.ui.EcuTime;

/**
 * Agenda de partidos en JSON ("diario").
 *
 * <p><b>Por qué existe:</b> hasta el 30-nov-2026 la agenda se raspaba de
 * {@code futbol-libre.app}, que el 1-dic-2026 dejó de resolver (NXDOMAIN global,
 * comprobado con 1.1.1.1 y 8.8.8.8): el <em>dominio</em> murió, no la red del
 * Fire TV. Sin esa fuente la app se quedaba sin partidos y pintaba "Sin
 * conexión" aunque hubiera internet.</p>
 *
 * <p>Los espejos vivos de Fútbol Libre (p. ej. {@code futbollibrego.org}) ya no
 * sirven la agenda en HTML: la piden a un JSON público que trae, por partido,
 * liga, hora (ya en UTC-5), equipos y la lista de <em>embeds</em> de proveedor
 * ({@code /embed/eventos.html?r=<base64>}). Ese base64 decodifica a una URL de
 * proveedor ({@code https://tvf90.com/1.php?stream=tudn}), exactamente el mismo
 * modelo de reproducción que ya implementa {@link StreamResolver}.</p>
 *
 * <p>Formato de un evento (verificado en vivo el 1-dic-2026):</p>
 * <pre>
 * {"id":43899,"attributes":{
 *    "diary_description":"Campeonato W de CONCACAF: \nEE. UU. vs Jamaica",
 *    "diary_hour":"20:30:00", "date_diary":"2026-12-01",
 *    "embeds":{"data":[{"attributes":{"embed_name":"TUDN USA",
 *              "embed_iframe":"/embed/eventos.html?r=aHR0cHM6Ly90dmY5MC5jb20vMy5waHA/c3RyZWFtPXR1ZG4="}}]}}}
 * </pre>
 *
 * <p>Si el host de la API cambia, se auto-descubre leyendo el {@code config.js}
 * de los espejos conocidos (ahí está la constante {@code AGENDA_URL}).</p>
 */
public final class DiarySource {

    private static final String TAG = "DiarySource";

    /** API pública del diario (la que usa futbollibrego.org en su config.js). */
    public static final String PRIMARY_URL = "https://api.wqxag.com/diaries.json";

    /**
     * Espejos desde los que se puede descubrir la API vigente: cada uno expone
     * {@code /js/config.js} con {@code export const AGENDA_URL = "…"}.
     */
    private static final String[] DISCOVERY_CONFIGS = {
            "https://futbollibrego.org/js/config.js",
            "https://futbollibretvhd.org/js/config.js",
            "https://futbollibretvplus.org/js/config.js"
    };

    private static final Pattern AGENDA_URL_DECL = Pattern.compile(
            "AGENDA_URL\\s*=\\s*[\"']([^\"']+)[\"']");

    private static final Pattern EMBED_B64 = Pattern.compile("[?&]r=([A-Za-z0-9+/=_-]{16,})");

    /** "Liga: Equipo A vs Equipo B" (la liga puede traer espacios y saltos). */
    private static final Pattern EVENT = Pattern.compile(
            "^(?:(.+?):\\s*)?(.+?)\\s+vs\\.?\\s+(.+)$",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    private static final Charset UTF8 = Charset.forName("UTF-8");

    /** URL de API ya resuelta en esta sesión (evita repetir el descubrimiento). */
    private static volatile String resolvedUrl;

    private DiarySource() {
    }

    /**
     * Descarga el diario y devuelve los partidos ya normalizados. Nunca lanza:
     * ante cualquier fallo devuelve una lista vacía (la agenda siempre tiene
     * otras fuentes, y la UI cae a la caché).
     */
    public static List<Match> fetch() {
        List<Match> out = new ArrayList<>();
        String json = download();
        if (json == null || json.isEmpty()) {
            Log.w(TAG, "Diario sin respuesta");
            return out;
        }
        try {
            out = parse(json);
            Log.i(TAG, "Diario: " + out.size() + " partidos");
        } catch (Exception e) {
            Log.w(TAG, "Diario ilegible: " + e.getMessage());
        }
        return out;
    }

    /** GET al JSON, con descubrimiento del host si el principal no responde. */
    private static String download() {
        String[] candidates = {
                resolvedUrl,
                PRIMARY_URL
        };
        for (String candidate : candidates) {
            String body = getQuiet(candidate);
            if (looksLikeAgenda(body)) {
                resolvedUrl = candidate;
                return body;
            }
        }
        // El host cambió: se pregunta a los espejos cuál es la API de hoy.
        String discovered = discoverAgendaUrl();
        if (discovered != null) {
            String body = getQuiet(discovered);
            if (looksLikeAgenda(body)) {
                Log.i(TAG, "Diario descubierto en " + discovered);
                resolvedUrl = discovered;
                return body;
            }
        }
        return null;
    }

    private static String getQuiet(String url) {
        if (url == null || url.isEmpty()) return null;
        try {
            return Http.get().getJson(url, null);
        } catch (Exception e) {
            Log.d(TAG, "Sin respuesta de " + url + ": " + e.getMessage());
            return null;
        }
    }

    /** ¿El cuerpo es una agenda JSON y no una página de error/HTML? */
    private static boolean looksLikeAgenda(String body) {
        if (body == null || body.length() < 2) return false;
        String head = body.trim();
        if (head.charAt(0) != '{' && head.charAt(0) != '[') return false;
        return head.contains("attributes") || head.contains("diary");
    }

    /** Lee {@code config.js} de los espejos y extrae la AGENDA_URL vigente. */
    private static String discoverAgendaUrl() {
        for (String config : DISCOVERY_CONFIGS) {
            String js = getQuietHtml(config);
            if (js == null) continue;
            Matcher m = AGENDA_URL_DECL.matcher(js);
            if (m.find()) {
                String url = m.group(1).trim();
                if (url.startsWith("http")) {
                    return url;
                }
            }
        }
        return null;
    }

    private static String getQuietHtml(String url) {
        try {
            return Http.get().get(url, null);
        } catch (Exception e) {
            Log.d(TAG, "config.js inaccesible en " + url + ": " + e.getMessage());
            return null;
        }
    }

    /** Convierte el JSON del diario en partidos. Lanza si el JSON es inválido. */
    public static List<Match> parse(String json) throws Exception {
        List<Match> result = new ArrayList<>();
        JSONObject root = new JSONObject(json);
        JSONArray events = root.optJSONArray("data");
        if (events == null) {
            // Algunas variantes devuelven el array en la raíz.
            events = new JSONArray(json);
        }
        for (int i = 0; i < events.length(); i++) {
            JSONObject event = events.optJSONObject(i);
            if (event == null) continue;
            JSONObject attrs = event.optJSONObject("attributes");
            if (attrs == null) attrs = event;

            Match match = toMatch(attrs, event.optString("id", ""));
            if (match != null) result.add(match);
        }
        return AgendaScraper.filterFootball(result);
    }

    private static Match toMatch(JSONObject attrs, String id) {
        String description = attrs.optString("diary_description", "").replace('\n', ' ').trim();
        Matcher m = EVENT.matcher(description);
        if (!m.matches()) {
            Log.d(TAG, "Evento sin equipos: " + description);
            return null;
        }
        String liga = m.group(1) == null ? "" : m.group(1).trim();
        String local = m.group(2).trim();
        String visitante = m.group(3).trim();
        if (local.isEmpty() || visitante.isEmpty()) return null;

        long startMs = EcuTime.parseEcuDateTime(
                attrs.optString("date_diary", ""), attrs.optString("diary_hour", ""));

        Match match = new Match();
        match.setId(id.isEmpty() ? "diary-" + Integer.toHexString(description.hashCode())
                : "diary-" + id);
        match.setLiga(liga);
        match.setLocal(local);
        match.setVisitante(visitante);
        if (startMs > 0) {
            match.setKickoffIso(EcuTime.isoUtc(startMs));
            match.setHora(EcuTime.horaEcu(startMs));
        }

        List<String> providers = embeds(attrs);
        if (!providers.isEmpty()) {
            match.setUrl(providerUrl(providers.get(0)));
            for (String provider : providers) {
                match.addLink(provider);
            }
            match.setSourceCount(providers.size());
        }
        return match;
    }

    /**
     * Embeds del evento como {@code "https://proveedor/1.php?stream=x|Nombre"}.
     * El sufijo tras {@code |} es la etiqueta visible del canal (lo usa la card).
     *
     * <p>Los embeds DRM ({@code /drm/...}) se dejan al final: ExoPlayer 1.8.1 no
     * puede reproducirlos, y como {@link Match#getUrl()} sale del primer embed,
     * un evento cuyo primer proveedor fuera DRM se abría con un enlace muerto.</p>
     */
    private static List<String> embeds(JSONObject attrs) {
        List<String> plain = new ArrayList<>();
        List<String> drm = new ArrayList<>();
        JSONObject embeds = attrs.optJSONObject("embeds");
        JSONArray list = embeds == null ? null : embeds.optJSONArray("data");
        if (list == null) return plain;
        for (int i = 0; i < list.length(); i++) {
            JSONObject embed = list.optJSONObject(i);
            if (embed == null) continue;
            JSONObject eattrs = embed.optJSONObject("attributes");
            if (eattrs == null) continue;
            String iframe = eattrs.optString("embed_iframe", "");
            String name = eattrs.optString("embed_name", "").trim();
            String url = decodeEmbed(iframe);
            if (url == null || url.isEmpty()) continue;
            String entry = name.isEmpty() ? url : url + "|" + name;
            List<String> target = url.toLowerCase(Locale.US).contains("/drm/") ? drm : plain;
            if (!target.contains(entry)) target.add(entry);
        }
        plain.addAll(drm);
        return plain;
    }

    /**
     * {@code /embed/eventos.html?r=<base64>} -> URL del proveedor.
     * Si no hay {@code r}, se devuelve el iframe tal cual (absoluto).
     */
    static String decodeEmbed(String iframe) {
        if (iframe == null || iframe.isEmpty()) return null;
        Matcher m = EMBED_B64.matcher(iframe);
        if (m.find()) {
            String decoded = decodeBase64(m.group(1));
            if (decoded != null && decoded.startsWith("http")) {
                return decoded;
            }
        }
        if (iframe.startsWith("//")) return "https:" + iframe;
        if (iframe.startsWith("/")) return null;   // ruta interna sin proveedor útil
        return iframe.startsWith("http") ? iframe : null;
    }

    /** Base64 estándar o URL-safe; null si no decodifica a texto legible. */
    private static String decodeBase64(String value) {
        if (value == null || value.isEmpty()) return null;
        byte[] bytes = null;
        try {
            bytes = Base64.decode(value, Base64.DEFAULT);
        } catch (Exception ignored) {
            try {
                bytes = Base64.decode(value, Base64.URL_SAFE);
            } catch (Exception alsoIgnored) {
                return null;
            }
        }
        if (bytes == null || bytes.length == 0) return null;
        String text = new String(bytes, UTF8).trim();
        String lower = text.toLowerCase(Locale.US);
        return (lower.startsWith("http://") || lower.startsWith("https://")) ? text : null;
    }

    /** Quita la etiqueta {@code |Nombre} de una entrada de proveedor. */
    static String providerUrl(String entry) {
        if (entry == null) return "";
        int bar = entry.indexOf('|');
        return bar < 0 ? entry.trim() : entry.substring(0, bar).trim();
    }
}
