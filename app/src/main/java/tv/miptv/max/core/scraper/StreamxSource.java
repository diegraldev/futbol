package tv.miptv.max.core.scraper;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import tv.miptv.max.core.model.Match;
import tv.miptv.max.core.net.Http;
import tv.miptv.max.ui.EcuTime;

/**
 * Agenda JSON de {@code streamxhd1.com} (verificada en vivo el 1-dic-2026).
 *
 * <p><b>Por qué existe:</b> el diario de {@link DiarySource} solo publica los
 * eventos que sus proveedores emiten con nombre de canal, y ese día no incluía,
 * por ejemplo, los cinco partidos de Copa del Rey. Este host sirve una agenda
 * con <em>servidores por evento</em> (mismo esquema {@code ?stream=<slug>} que
 * resuelve {@link StreamResolver}), así que aporta partidos realmente jugables
 * que el diario no tiene.</p>
 *
 * <p>Formato (resumido):</p>
 * <pre>
 * {"sports":[{"id":"football","leagues":[{"name":"Copa del Rey","events":[
 *    {"title":"Numancia vs Athletic Club","league":"Copa del Rey",
 *     "time":"2026-12-01T15:00:00-05:00","timezone":"America/Lima",
 *     "homeTeam":"Numancia","awayTeam":"Athletic Club",
 *     "servers":[{"name":"ESPN +","url":"https://streamxhd1.com/live1.php?stream=espnplus1",
 *                 "type":"iframe","active":true}]}]}]}]}
 * </pre>
 *
 * <p>Las horas vienen con offset ({@code -05:00} = America/Lima = Ecuador) o
 * "de pared" sin offset ("2026-12-01 15:00"); ambas se normalizan a UTC y se
 * pintan en hora de Ecuador.</p>
 */
public final class StreamxSource {

    private static final String TAG = "StreamxSource";

    /** Agenda diaria del host (actualizada cada pocos minutos). */
    public static final String PRIMARY_URL = "https://streamxhd1.com/eventos.json";

    private static final String REFERER = "https://streamxhd1.com/";

    /** {@code 2026-12-01T15:00:00-05:00} o {@code 2026-12-01 15:00}. */
    private static final Pattern DATE_TIME = Pattern.compile(
            "(\\d{4}-\\d{2}-\\d{2})[T ](\\d{2}:\\d{2})(?::(\\d{2}))?");

    /** Offset de la hora publicada, si lo trae. */
    private static final Pattern OFFSET = Pattern.compile("([+-])(\\d{2}):?(\\d{2})\\s*$");

    private static final Pattern VS = Pattern.compile(
            "\\s+vs\\.?\\s+", Pattern.CASE_INSENSITIVE);

    /** Zona de la agenda (America/Lima) frente a Ecuador: mismo offset, UTC-5. */
    private static final int ECU_OFFSET_MINUTES = -300;

    private StreamxSource() {
    }

    /**
     * Descarga la agenda y devuelve los partidos del catálogo curado. Nunca
     * lanza: si el host no responde devuelve una lista vacía (la app tiene las
     * otras fuentes).
     */
    public static List<Match> fetch() {
        List<Match> out = new ArrayList<>();
        String json = null;
        try {
            json = Http.get().getJson(PRIMARY_URL, REFERER);
        } catch (Exception e) {
            Log.d(TAG, "Agenda no disponible: " + e.getMessage());
            return out;
        }
        if (json == null || json.isEmpty() || !json.contains("sports")) {
            Log.w(TAG, "Agenda vacía o ilegible");
            return out;
        }
        try {
            out = parse(json, System.currentTimeMillis());
            Log.i(TAG, "Agenda streamx: " + out.size() + " partidos del catálogo");
        } catch (Exception e) {
            Log.w(TAG, "Agenda ilegible: " + e.getMessage());
        }
        return out;
    }

    /**
     * Convierte el JSON en partidos. Solo fútbol, solo catálogo curado y solo
     * ayer/hoy/mañana (la agenda publica el día en curso).
     */
    static List<Match> parse(String json, long nowMs) throws Exception {
        List<Match> result = new ArrayList<>();
        long now = nowMs > 0 ? nowMs : System.currentTimeMillis();
        JSONObject root = new JSONObject(json);
        JSONArray sports = root.optJSONArray("sports");
        if (sports == null) return result;

        for (int i = 0; i < sports.length(); i++) {
            JSONObject sport = sports.optJSONObject(i);
            if (sport == null || !isFootballSport(sport)) continue;
            JSONArray leagues = sport.optJSONArray("leagues");
            if (leagues == null) continue;
            for (int j = 0; j < leagues.length(); j++) {
                JSONObject league = leagues.optJSONObject(j);
                if (league == null) continue;
                String leagueName = league.optString("name", "").trim();
                JSONArray events = league.optJSONArray("events");
                if (events == null) continue;
                for (int k = 0; k < events.length(); k++) {
                    JSONObject event = events.optJSONObject(k);
                    if (event == null) continue;
                    Match match = toMatch(event, leagueName, now);
                    if (match != null) result.add(match);
                }
            }
        }
        // Un solo embudo para todos los carriles: fútbol + catálogo curado.
        return AgendaScraper.filterFootball(result);
    }

    private static boolean isFootballSport(JSONObject sport) {
        String id = sport.optString("id", "").toLowerCase(Locale.US);
        if (id.equals("football") || id.equals("futbol") || id.equals("fútbol")
                || id.equals("soccer")) {
            return true;
        }
        String name = sport.optString("name", "").toLowerCase(Locale.US);
        return name.contains("fútbol") || name.contains("futbol") || name.contains("football");
    }

    private static Match toMatch(JSONObject event, String leagueName, long now) {
        String liga = event.optString("league", "").trim();
        if (liga.isEmpty()) liga = leagueName;
        if (liga.isEmpty()) return null;
        if (!AgendaScraper.isAllowedCompetition(liga, null)) {
            Log.d(TAG, "Descartado (fuera del catálogo): " + liga);
            return null;
        }

        String home = event.optString("homeTeam", "").trim();
        String away = event.optString("awayTeam", "").trim();
        if (home.isEmpty() || away.isEmpty()) {
            String title = event.optString("title", "").trim();
            String[] teams = VS.split(title, 2);
            if (teams.length != 2) return null;
            home = teams[0].trim();
            away = teams[1].trim();
        }
        if (home.isEmpty() || away.isEmpty()) return null;

        long start = parseStart(event.optString("time", ""));
        if (start <= 0) return null;
        // Agenda del día: ayer/hoy/mañana. Cualquier otra fecha es ruido.
        int offset = EcuTime.dayOffsetEcu(EcuTime.isoUtc(start), now);
        if (offset != -1 && offset != 0 && offset != 1) return null;

        Match match = new Match();
        match.setId("sx-" + Integer.toHexString((home + away + start).hashCode()));
        match.setLiga(liga);
        match.setLocal(home);
        match.setVisitante(away);
        match.setKickoffIso(EcuTime.isoUtc(start));
        match.setHora(EcuTime.horaEcu(start));
        match.setPais("");

        List<String> links = servers(event);
        if (!links.isEmpty()) {
            match.setUrl(providerUrl(links.get(0)));
            for (String link : links) {
                match.addLink(link);
            }
            match.setSourceCount(links.size());
        }
        if (isFinished(event)) {
            match.setFinalizado(true);
        }
        return match;
    }

    /**
     * Servidores del evento como {@code "url|Nombre"}. Los DRM
     * ({@code /drm/}) van al final: ExoPlayer 1.8.1 no los reproduce y así no
     * quedan nunca como primer intento.
     */
    private static List<String> servers(JSONObject event) {
        List<String> plain = new ArrayList<>();
        List<String> drm = new ArrayList<>();
        JSONArray servers = event.optJSONArray("servers");
        if (servers == null) return plain;
        for (int i = 0; i < servers.length(); i++) {
            JSONObject server = servers.optJSONObject(i);
            if (server == null) continue;
            if (server.has("active") && !server.optBoolean("active", true)) continue;
            String url = canonicalProvider(server.optString("url", "").trim());
            if (url.isEmpty() || !url.startsWith("http")) continue;
            String name = server.optString("name", "").trim();
            String entry = name.isEmpty() ? url : url + "|" + name;
            List<String> target = isDrm(url) ? drm : plain;
            if (!target.contains(entry)) target.add(entry);
        }
        plain.addAll(drm);
        return plain;
    }

    /** Hosts de proveedor que {@link StreamResolver} sabe abrir. */
    private static final String[] KNOWN_PROVIDER_HOSTS = {
            "//streamtp99a.sbs", "//tvf90.com", "//la18hd.su", "//streamxhd1.com"};

    /**
     * Normaliza el host del servidor.
     *
     * <p>Verificado el 1-dic-2026: los eventos de Copa del Rey publican
     * {@code https://stream04.lat/libre/live1.php?stream=espnplus3}, que es un
     * iframe vacío hacia {@code streamxhd.sbs} (sin manifiesto). El mismo slug
     * en el host de la agenda sí entrega HLS ({@code khala.futvivosk.com}…), así
     * que se reescribe al proveedor real en vez de gastar el primer intento en
     * un host que no reproduce.</p>
     */
    static String canonicalProvider(String url) {
        if (url == null || url.isEmpty()) return "";
        String lower = url.toLowerCase(Locale.US);
        for (String host : KNOWN_PROVIDER_HOSTS) {
            if (lower.contains(host)) return url;
        }
        if (isDrm(lower)) return url;
        String slug = slugOf(url);
        if (slug.isEmpty()) return url;
        return "https://streamxhd1.com/live1.php?stream=" + slug;
    }

    /** {@code "...?stream=abc&x=1"} -> {@code abc}. */
    private static String slugOf(String url) {
        int at = url.indexOf("?stream=");
        if (at < 0) at = url.indexOf("&stream=");
        if (at < 0) return "";
        String rest = url.substring(at + "?stream=".length());
        int amp = rest.indexOf('&');
        return (amp < 0 ? rest : rest.substring(0, amp)).trim();
    }

    private static boolean isDrm(String url) {
        return url != null && url.toLowerCase(Locale.US).contains("/drm/");
    }

    /** {@code "url|Nombre"} -> {@code "url"}. */
    static String providerUrl(String entry) {
        if (entry == null) return "";
        int bar = entry.indexOf('|');
        return bar < 0 ? entry.trim() : entry.substring(0, bar).trim();
    }

    private static boolean isFinished(JSONObject event) {
        String status = event.optString("status", "").toLowerCase(Locale.US);
        if (status.isEmpty()) return false;
        return status.contains("final") || status.contains("finito")
                || status.contains("termin") || status.contains("ended");
    }

    /**
     * Instante UTC de la hora publicada.
     *
     * <p>Acepta {@code 2026-12-01T15:00:00-05:00} y {@code 2026-12-01 15:00}.
     * Sin offset se asume la zona de la agenda (America/Lima = UTC-5).</p>
     */
    static long parseStart(String value) {
        if (value == null || value.trim().isEmpty()) return -1L;
        String text = value.trim();
        Matcher m = DATE_TIME.matcher(text);
        if (!m.find()) return -1L;
        String date = m.group(1);
        String hour = m.group(3) == null ? m.group(2) + ":00" : m.group(2) + ":" + m.group(3);
        // La hora de pared se interpreta primero como Ecuador (UTC-5)…
        long wall = EcuTime.parseEcuDateTime(date, hour);
        if (wall <= 0) return -1L;
        // …y se corrige si el evento declara otro offset.
        Matcher offset = OFFSET.matcher(text.substring(m.end()));
        int offsetMinutes = ECU_OFFSET_MINUTES;
        if (offset.find()) {
            int sign = "+".equals(offset.group(1)) ? 1 : -1;
            offsetMinutes = sign * (Integer.parseInt(offset.group(2)) * 60
                    + Integer.parseInt(offset.group(3)));
        }
        long ms = wall - (ECU_OFFSET_MINUTES - offsetMinutes) * 60L * 1000L;
        return ms > 0 ? ms : -1L;
    }
}
