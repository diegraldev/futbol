package tv.miptv.max.core.scraper;

import android.util.Log;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import tv.miptv.max.core.model.Match;
import tv.miptv.max.core.net.Http;

/**
 * Scrapes the agenda/fixtures pages of several free-stream sites. Every source
 * is independent: if one fails (network, layout change, 403 ...) we simply skip
 * it and keep the results from the others.
 */
public final class AgendaScraper {

    private static final String TAG = "AgendaScraper";

    /**
     * Fuentes verificadas vivas el 30-nov-2026 (curl + foros).
     * Las antiguas (pelotalibres.net, futbollibre.kim, futbol-libres.su,
     * futbollibrex.net) fueron incautadas o murieron: se descartan.
     * #1 futbol-libre.app es la única con agenda real server-side + API de playback.
     */
    public static final String[] DEFAULT_SOURCES = {
            "https://futbol-libre.app/futbollibre",
            "https://futbol-libre.app/agenda",
            "https://rojadirecta.st/",
            "https://tvrojadirecta.info/",
            "https://pirlotv.la/home.php",
            "https://alangulotv.cx/"
    };

    /** API de playback de futbol-libre.app: slug -> URL real del embed. */
    private static final String FL_PLAYBACK =
            "https://futbol-libre.app/api/direct-playback.php?type=channel&slug=%s&server=4";

    /**
     * Resuelve el stream definitivo para un partido usando la API de Fútbol Libre.
     * Devuelve la URL del embed, o null si la fuente no responde.
     */
    public static String resolvePlaybackUrl(String slug) {
        if (slug == null || slug.trim().isEmpty()) return null;
        try {
            String json = Http.get().get(String.format(FL_PLAYBACK, slug.trim()),
                    "https://futbol-libre.app/futbollibre");
            if (json == null || json.isEmpty()) return null;
            // {"success":true,"kind":"iframe","url":"https://..."}
            Matcher u = Pattern.compile("\"url\"\\s*:\\s*\"([^\"]+)\"").matcher(json);
            if (u.find()) {
                return u.group(1).replace("\\/", "/");
            }
        } catch (Exception e) {
            Log.w(TAG, "Playback API falló para " + slug + ": " + e.getMessage());
        }
        return null;
    }

    private static final Pattern LINK_TIME = Pattern.compile(
            "<a\\b[^>]*href=['\"]([^'\"]+)['\"][^>]*>\\s*"
                    + "(?:<time\\b[^>]*datetime=['\"]([^'\"]+)['\"][^>]*>)?\\s*"
                    + "(.*?)\\s*</a>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    private static final Pattern TIME_TAG = Pattern.compile(
            "<time\\b[^>]*datetime=['\"]([^'\"]+)['\"][^>]*>",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern TEAM_SPLIT = Pattern.compile(
            "\\s*(?:vs\\.?|vs\\.|-|–|—|\\|)\\s*", Pattern.CASE_INSENSITIVE);

    private static final Pattern HTML_TAG = Pattern.compile("<[^>]+>");
    private static final Pattern WS = Pattern.compile("\\s+");

    private AgendaScraper() {
    }

    /**
     * Fetch all configured sources and merge the matches. Deduplicates by
     * normalized title + kick-off time.
     */
    public static List<Match> scrapeAll() {
        return scrapeAll(DEFAULT_SOURCES);
    }

    public static List<Match> scrapeAll(String[] sources) {
        List<Match> all = new ArrayList<>();
        if (sources == null) {
            return all;
        }
        for (String source : sources) {
            if (source == null || source.trim().isEmpty()) {
                continue;
            }
            String url = source.trim();
            try {
                List<Match> matches = scrapeSource(url);
                Log.i(TAG, "Source " + url + " -> " + matches.size() + " partidos");
                all.addAll(matches);
            } catch (Exception e) {
                Log.w(TAG, "Fuente fallida: " + url + " (" + e.getMessage() + ")");
            }
        }
        return deduplicate(all);
    }

    /** Fetch and parse a single source page. */
    public static List<Match> scrapeSource(String sourceUrl) throws IOException {
        String html = Http.get().get(sourceUrl, null);
        return parse(html, sourceUrl);
    }

    /** Parse an agenda HTML page into matches. Public for testing/reuse. */
    public static List<Match> parse(String html, String baseUrl) {
        List<Match> result = new ArrayList<>();
        if (html == null || html.isEmpty()) {
            return result;
        }
        // Formato futbol-libre.app: <time datetime="2026-11-30T...Z"> dentro de tarjetas
        // con data-source-instant. Extraemos también este patrón antes del genérico.
        parseFutbolLibreApp(html, baseUrl, result);

        Matcher m = LINK_TIME.matcher(html);
        while (m.find()) {
            String href = m.group(1);
            String datetime = m.group(2);
            String anchorText = clean(m.group(3));

            if (href == null || anchorText.isEmpty()) {
                continue;
            }
            String absolute = resolve(baseUrl, href);
            if (absolute == null || !isCandidateLink(absolute)) {
                continue;
            }

            String[] teams = splitTeams(anchorText);
            if (teams == null) {
                continue;
            }

            Match match = new Match();
            match.setId(Integer.toHexString(absolute.hashCode()));
            match.setLocal(teams[0]);
            match.setVisitante(teams[1]);
            match.setHora(formatTime(datetime));
            match.setLiga(guessLeague(html, m.start(), anchorText));
            match.setPais(guessCountry(baseUrl));
            match.setUrl(absolute);
            match.addLink(absolute);
            result.add(match);
        }
        return result;
    }

    /** Parse specifically the card layout used by futbol-libre.app / agenda18. */
    private static void parseFutbolLibreApp(String html, String baseUrl, List<Match> result) {
        // Cada partido: <time datetime="...">Hora</time> ... <a ...>Local - Visitante</a>
        Pattern card = Pattern.compile(
                "<time\\b[^>]*datetime=['\"]([^'\"]+)['\"][^>]*>(.*?)</time>"
                        + "([\\s\\S]{0,2500}?)"
                        + "<a\\b[^>]*href=['\"]([^'\"]+)['\"][^>]*>(.*?)</a>",
                Pattern.CASE_INSENSITIVE);
        Matcher c = card.matcher(html);
        while (c.find()) {
            String datetime = c.group(1);
            String href = c.group(4);
            String anchor = clean(c.group(5));
            String[] teams = splitTeams(anchor);
            if (teams == null) continue;
            String absolute = resolve(baseUrl, href);
            if (absolute == null) continue;
            Match match = new Match();
            match.setId(Integer.toHexString(absolute.hashCode()));
            match.setLocal(teams[0]);
            match.setVisitante(teams[1]);
            match.setHora(formatTime(datetime));
            match.setLiga(guessLeague(html, c.start(), anchor));
            match.setPais("Español");
            match.setUrl(absolute);
            match.addLink(absolute);
            result.add(match);
        }
    }

    private static boolean isCandidateLink(String url) {
        String lower = url.toLowerCase();
        return lower.contains("partido") || lower.contains("match")
                || lower.contains("en-vivo") || lower.contains("envivo")
                || lower.contains("stream") || lower.contains("/live")
                || lower.contains("ver-") || lower.contains("/juego");
    }

    private static String[] splitTeams(String text) {
        String[] parts = TEAM_SPLIT.split(text, 2);
        if (parts.length != 2) {
            return null;
        }
        String local = clean(parts[0]);
        String visitante = clean(parts[1]);
        if (local.isEmpty() || visitante.isEmpty()) {
            return null;
        }
        if (local.length() > 60) {
            local = local.substring(0, 60);
        }
        if (visitante.length() > 60) {
            visitante = visitante.substring(0, 60);
        }
        return new String[]{local, visitante};
    }

    /** Try to pick up the closest league heading preceding the link. */
    private static String guessLeague(String html, int position, String fallback) {
        int from = Math.max(0, position - 1500);
        String context = html.substring(from, Math.min(html.length(), position));
        Matcher h = Pattern.compile(
                "<h[1-5][^>]*>(.*?)</h[1-5]>",
                Pattern.CASE_INSENSITIVE | Pattern.DOTALL).matcher(context);
        String league = "";
        while (h.find()) {
            league = clean(h.group(1));
        }
        if (league.isEmpty()) {
            String[] parts = fallback.split("\\s*-\\s*");
            league = parts.length > 1 ? clean(parts[0]) : "Fútbol";
        }
        return league.isEmpty() ? "Fútbol" : league;
    }

    private static String guessCountry(String baseUrl) {
        String lower = baseUrl.toLowerCase();
        if (lower.contains(".mx") || lower.contains("mexico")) return "México";
        if (lower.contains(".es") || lower.contains("spain")) return "España";
        if (lower.contains(".ar") || lower.contains("argentina")) return "Argentina";
        if (lower.contains(".cl") || lower.contains("chile")) return "Chile";
        if (lower.contains(".co") || lower.contains("colombia")) return "Colombia";
        return "Internacional";
    }

    private static String formatTime(String datetime) {
        if (datetime == null || datetime.isEmpty()) {
            return "";
        }
        String value = datetime.trim();
        // ISO-8601: 2026-11-30T20:00:00+01:00 -> 20:00
        Pattern iso = Pattern.compile("T(\\d{2}:\\d{2})");
        Matcher m = iso.matcher(value);
        if (m.find()) {
            return m.group(1);
        }
        if (value.length() <= 12) {
            return value;
        }
        return value.substring(0, 5);
    }

    private static String clean(String s) {
        if (s == null) {
            return "";
        }
        String noTags = HTML_TAG.matcher(s).replaceAll(" ");
        noTags = noTags.replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replace("&#039;", "'")
                .replace("&quot;", "\"")
                .replace("&deg;", "°");
        return WS.matcher(noTags).replaceAll(" ").trim();
    }

    private static String resolve(String base, String href) {
        if (href == null || href.trim().isEmpty()) {
            return null;
        }
        String h = href.trim();
        if (h.startsWith("//")) {
            h = "https:" + h;
        }
        try {
            URI uri = new URI(h);
            if (uri.isAbsolute()) {
                return h;
            }
            return new URI(base).resolve(h).toString();
        } catch (URISyntaxException e) {
            return null;
        }
    }

    private static List<Match> deduplicate(List<Match> input) {
        List<Match> out = new ArrayList<>();
        Map<String, Match> seen = new LinkedHashMap<>();
        for (Match match : input) {
            String key = (match.getLocal() + "|" + match.getVisitante() + "|" + match.getHora())
                    .toLowerCase();
            if (!seen.containsKey(key)) {
                seen.put(key, match);
                out.add(match);
            } else {
                // Keep all discovered stream links for the same fixture.
                Match existing = seen.get(key);
                for (String link : match.getLinks()) {
                    existing.addLink(link);
                }
            }
        }
        return out;
    }
}
