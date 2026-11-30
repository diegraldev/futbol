package tv.miptv.max.core.scraper;

import android.util.Log;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import tv.miptv.max.core.model.LiveChannel;
import tv.miptv.max.core.model.Match;
import tv.miptv.max.core.net.Http;
import tv.miptv.max.ui.EcuTime;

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
     *
     * <p>QA 30-nov: {@code rojadirecta.st}, {@code tvrojadirecta.info},
     * {@code pirlotv.la} y {@code alangulotv.cx} devolvían 0 partidos jugables
     * (sin horarios o sin reproductor) y solo añadían ~4 fetches de latencia por
     * refresco, así que se eliminan (docs/SOURCES_DEEP_RESEARCH.md §5.4).</p>
     */
    public static final String[] DEFAULT_SOURCES = {
            "https://futbol-libre.app/futbollibre",
            "https://futbol-libre.app/agenda"
    };

    /** API de playback de futbol-libre.app: slug -> URL real del embed. */
    private static final String FL_PLAYBACK =
            "https://futbol-libre.app/api/direct-playback.php?type=channel&slug=%s&server=4";

    /** Proveedor 24/7 verificado (mismo que usan los eventos). */
    private static final String CHANNEL_PROVIDER =
            "https://streamtp99a.sbs/global1.php?stream=";

    /** server-1 (tvf90.com): el proveedor que más canales 24/7 ofrece (§3.1). */
    private static final String CHANNEL_PROVIDER_TVF90 =
            "https://tvf90.com/1.php?stream=";

    // Scraping en paralelo: 4 hilos como máximo y un tope global de espera
    // para que una fuente caída no bloquee la UI durante 30+ segundos.
    private static final int MAX_THREADS = 4;
    private static final long PER_SOURCE_TIMEOUT_MS = 9000L;
    private static final long OVERALL_TIMEOUT_MS = 15000L;

    /** Ventana de HTML que se inspecciona después de cada tarjeta. */
    private static final int CARD_TAIL_WINDOW = 1500;

    /**
     * Resuelve el stream definitivo para un partido usando la API de Fútbol Libre.
     * Devuelve la URL del embed, o null si la fuente no responde.
     * (Compatibilidad: el flujo real vive en {@link StreamResolver}.)
     */
    public static String resolvePlaybackUrl(String slug) {
        if (slug == null || slug.trim().isEmpty()) return null;
        try {
            String json = Http.get().getJson(String.format(FL_PLAYBACK, slug.trim()),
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

    private static final Pattern SOURCE_COUNT = Pattern.compile(
            "<span[^>]*class=[\"'][^\"']*source-agenda-count[^\"']*[\"'][^>]*>\\s*(\\d+)\\s*</span>",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern TEAM_SPLIT = Pattern.compile(
            "\\s*(?:vs\\.?|vs\\.|-|–|—|\\|)\\s*", Pattern.CASE_INSENSITIVE);

    private static final Pattern HTML_TAG = Pattern.compile("<[^>]+>");
    private static final Pattern WS = Pattern.compile("\\s+");

    /**
     * Competiciones claramente NO futbolísticas que la agenda de futbol-libre
     * intercala (QA 30-nov: 44 % del día era NBA/NHL/NFL/FIBA/pádel). Mi Fútbol
     * TV debe mostrar fútbol puro.
     */
    private static final Pattern NON_FOOTBALL = Pattern.compile(
            "(?i)\\b(nba|nhl|nfl|mlb|fiba|ufc|wwe|boxeo|boxing|tenis|tennis|atp|wta|"
                    + "formula 1|f[oó]rmula 1|f1|motogp|moto gp|ciclismo|beisbol|b[eé]isbol|"
                    + "baseball|lvbp|lmp|p[aá]del|pickleball|centre court|sports)\\b");

    /** Equipos de la Liga Colombiana de Béisbol (no son clubes de fútbol). */
    private static final Pattern BASEBALL_TEAMS = Pattern.compile(
            "(?i)(leones de barranquilla|toros de sincelejo|vaqueros de monter[ií]a|"
                    + "caimanes de barranquilla|tigres de cartagena)");

    private AgendaScraper() {
    }

    /**
     * Orden del día para la UI: EN VIVO primero, luego PRÓXIMOS y al final los
     * FINALIZADOS. Dentro de cada estado manda el prestigio de la liga y, por
     * último, el horario de inicio ascendente.
     */
    public static void sortByLeague(List<Match> matches) {
        if (matches == null) return;
        final long now = System.currentTimeMillis();
        Collections.sort(matches, new Comparator<Match>() {
            @Override
            public int compare(Match a, Match b) {
                int sa = stateRank(a, now);
                int sb = stateRank(b, now);
                if (sa != sb) return sa - sb;

                int ra = rank(a.getLiga());
                int rb = rank(b.getLiga());
                if (ra != rb) return ra - rb;

                long ta = kickoffMs(a);
                long tb = kickoffMs(b);
                if (ta != tb) return ta < tb ? -1 : 1;

                String la = a.getLiga() == null ? "" : a.getLiga();
                String lb = b.getLiga() == null ? "" : b.getLiga();
                int c = la.compareToIgnoreCase(lb);
                if (c != 0) return c;

                String ha = a.getHora() == null ? "" : a.getHora();
                String hb = b.getHora() == null ? "" : b.getHora();
                return ha.compareTo(hb);
            }
        });
    }

    private static int stateRank(Match m, long now) {
        EcuTime.Estado estado = EcuTime.clasificar(m.getKickoffIso(), now).estado;
        if (estado == EcuTime.Estado.EN_VIVO) return 0;
        if (estado == EcuTime.Estado.PROXIMO) return 1;
        return 2;
    }

    private static long kickoffMs(Match m) {
        long ms = EcuTime.parseIso(m.getKickoffIso());
        return ms < 0 ? Long.MAX_VALUE : ms;
    }

    /**
     * Prestigio de liga (menor = más importante):
     * Champions/UEFA, Premier, LaLiga, Serie A, Bundesliga, Ligue 1,
     * Libertadores/Sudamericana, LigaPro/Ecuador, Argentina, Brasileirão,
     * Liga MX, Mundial/Copa, Otros.
     */
    private static int rank(String liga) {
        if (liga == null) return 12;
        String l = liga.toLowerCase(Locale.US);
        if (l.contains("champions") || l.contains("uefa")) return 0;
        if (l.contains("premier") || l.contains("epl")) return 1;
        if (l.contains("laliga") || l.contains("la liga")) return 2;
        // Ecuador antes de "serie a": su liga se llama "LigaPro Serie A".
        if (l.contains("ligapro") || l.contains("liga pro") || l.contains("ecuador")) return 7;
        if (l.contains("serie a") || l.contains("serie-a")) return 3;
        if (l.contains("bundesliga")) return 4;
        if (l.contains("ligue 1") || l.contains("ligue1")) return 5;
        if (l.contains("libertadores") || l.contains("sudamericana") || l.contains("conmebol")) return 6;
        if (l.contains("argentina") || l.contains("liga profesional")) return 8;
        if (l.contains("brasil") || l.contains("brasileir") || l.contains("brasileirão")) return 9;
        if (l.contains("mexico") || l.contains("méxico") || l.contains("liga mx")) return 10;
        if (l.contains("mundial") || l.contains("world cup") || l.contains("copa")) return 11;
        return 12;
    }

    /**
     * Categoría canónica de una liga. Una de: CHAMPIONS, PREMIER, LALIGA,
     * SERIEA, BUNDESLIGA, LIGUE1, SUDAMERICA, OTROS.
     */
    public static String normalizeLeagueCategory(String liga) {
        if (liga == null) return "OTROS";
        String l = liga.toLowerCase(Locale.US);
        if (l.contains("champions") || l.contains("uefa")) return "CHAMPIONS";
        if (l.contains("premier") || l.contains("epl")) return "PREMIER";
        if (l.contains("laliga") || l.contains("la liga")) return "LALIGA";
        if (l.contains("serie a") || l.contains("serie-a")) return "SERIEA";
        if (l.contains("bundesliga")) return "BUNDESLIGA";
        if (l.contains("ligue 1") || l.contains("ligue1")) return "LIGUE1";
        if (l.contains("libertadores") || l.contains("sudamericana") || l.contains("conmebol")) {
            return "SUDAMERICA";
        }
        return "OTROS";
    }

    /**
     * Canales 24/7 curados y verificados en vivo el 30-nov-2026.
     *
     * <p>Correcciones del QA ({@code logs/qa-audit.md} §4):</p>
     * <ul>
     *   <li>{@code tycsports} → {@code tyc} (el viejo daba HTTP 500).</li>
     *   <li>{@code dsports2}, {@code dazn1}, {@code m_laliga} y {@code golperu}
     *       estaban muertos: se sustituyen por equivalentes vivos servidos por
     *       tvf90.com (server-1) o por slugs alternativos ya comprobados.</li>
     * </ul>
     *
     * <p>Cada canal lleva su URL de proveedor explícita en el primer intento;
     * {@link StreamResolver#resolveChannel} sigue probando el resto de espejos.</p>
     */
    public static List<LiveChannel> getDefaultChannels() {
        List<LiveChannel> channels = new ArrayList<>();
        // Espn: el slug correcto en tvf90/la18hd es espn_usa (espn da 404).
        channels.add(new LiveChannel("espn", "ESPN", "ESPN", tvf90("espn_usa")));
        channels.add(channel("espn2", "ESPN 2", "ESPN"));
        channels.add(channel("espn3", "ESPN 3", "ESPN"));
        channels.add(new LiveChannel("espn4", "ESPN 4", "ESPN", tvf90("espn4mx")));
        channels.add(channel("tntar", "TNT Sports AR", "Argentina"));
        channels.add(channel("tyc", "TyC Sports", "Argentina")); // QA: tyc vivo
        channels.add(channel("dsports", "DSports", "Latinoamérica"));
        channels.add(channel("dsportsplus", "DSports+", "Latinoamérica"));
        channels.add(channel("winplus", "Win Sports+", "Colombia"));
        channels.add(channel("fox1ar", "Fox Sports 1", "Argentina"));
        channels.add(new LiveChannel("fox2ar", "Fox Sports 2", "Argentina",
                tvf90("foxsports2_usa")));
        channels.add(new LiveChannel("dazn1", "DAZN 1", "Internacional", tvf90("dazn1")));
        channels.add(new LiveChannel("movistar", "Movistar LaLiga", "España",
                tvf90("movistar")));
        channels.add(channel("tntsports", "TNT Sports Chile", "Chile"));
        channels.add(channel("liga1max", "Liga 1 Max", "Perú"));
        return channels;
    }

    private static LiveChannel channel(String slug, String name, String category) {
        return new LiveChannel(slug, name, category, CHANNEL_PROVIDER + slug);
    }

    private static String tvf90(String slug) {
        return CHANNEL_PROVIDER_TVF90 + slug;
    }

    /**
     * Descarga todas las fuentes en paralelo y fusiona los partidos.
     * Deduplica por título + hora de inicio.
     */
    public static List<Match> scrapeAll() {
        return scrapeAll(DEFAULT_SOURCES);
    }

    public static List<Match> scrapeAll(String[] sources) {
        final List<Match> all = new ArrayList<>();
        if (sources == null || sources.length == 0) {
            return all;
        }

        List<String> urls = new ArrayList<>();
        for (String source : sources) {
            if (source == null) continue;
            String url = source.trim();
            if (!url.isEmpty() && !urls.contains(url)) {
                urls.add(url);
            }
        }
        if (urls.isEmpty()) {
            return all;
        }

        int threads = Math.min(MAX_THREADS, urls.size());
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<Future<List<Match>>> futures = new ArrayList<>(urls.size());
        try {
            for (final String url : urls) {
                futures.add(pool.submit(new Callable<List<Match>>() {
                    @Override
                    public List<Match> call() {
                        try {
                            List<Match> matches = scrapeSource(url);
                            Log.i(TAG, "Source " + url + " -> " + matches.size() + " partidos");
                            return matches;
                        } catch (Exception e) {
                            Log.w(TAG, "Fuente fallida: " + url + " (" + e.getMessage() + ")");
                            return new ArrayList<>();
                        }
                    }
                }));
            }

            // Se respeta el orden de las fuentes (primaria primero) y se corta
            // en cuanto se agota el presupuesto global de espera.
            long deadline = System.currentTimeMillis() + OVERALL_TIMEOUT_MS;
            for (Future<List<Match>> future : futures) {
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0) {
                    future.cancel(true);
                    Log.w(TAG, "Presupuesto de scraping agotado; fuente descartada");
                    continue;
                }
                long wait = Math.min(remaining, PER_SOURCE_TIMEOUT_MS);
                try {
                    List<Match> matches = future.get(wait, TimeUnit.MILLISECONDS);
                    if (matches != null) {
                        all.addAll(matches);
                    }
                } catch (TimeoutException e) {
                    future.cancel(true);
                    Log.w(TAG, "Fuente sin respuesta en " + wait + " ms; se omite");
                } catch (InterruptedException e) {
                    future.cancel(true);
                    Thread.currentThread().interrupt();
                    break;
                } catch (ExecutionException e) {
                    Log.w(TAG, "Fuente falló: " + e.getMessage());
                }
            }
        } finally {
            pool.shutdownNow();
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

        // Si la página es la agenda de futbol-libre.app ya tenemos las tarjetas
        // reales (con fuentes y hora). El parser genérico solo aportaba ruido:
        // enlaces "#source=" tomados por partidos y filas FT.
        if (!result.isEmpty()) {
            return filterFootball(result);
        }

        Matcher m = LINK_TIME.matcher(html);
        while (m.find()) {
            String href = m.group(1);
            String datetime = m.group(2);
            String anchorText = clean(m.group(3));

            if (href == null || anchorText.isEmpty()) {
                continue;
            }
            // Los botones de fuente (/match/slug#source=123) no son partidos.
            if (href.contains("#source=")) {
                continue;
            }
            // Las filas de la agenda empiezan por la hora ("19:30 Liga: A – B").
            if (anchorText.matches("^\\d{1,2}:\\d{2}.*")) {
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
        return filterFootball(result);
    }

    /** Mi Fútbol TV = solo fútbol: descarta NBA/NHL/NFL/FIBA/béisbol/pádel/tenis… */
    private static List<Match> filterFootball(List<Match> input) {
        List<Match> out = new ArrayList<>(input.size());
        for (Match match : input) {
            if (isFootballEvent(match)) {
                out.add(match);
            } else {
                Log.d(TAG, "Descartado (no fútbol): " + match.getLiga() + " · " + match.getTitle());
            }
        }
        return out;
    }

    private static boolean isFootballEvent(Match match) {
        if (match == null) return false;
        String liga = match.getLiga() == null ? "" : match.getLiga();
        String teams = (match.getLocal() == null ? "" : match.getLocal()) + " "
                + (match.getVisitante() == null ? "" : match.getVisitante());
        if (NON_FOOTBALL.matcher(liga).find()) return false;
        if (BASEBALL_TEAMS.matcher(teams).find()) return false;
        return true;
    }

    /** Parse the real card layout of futbol-libre.app (verificado 30-nov-2026). */
    private static void parseFutbolLibreApp(String html, String baseUrl, List<Match> result) {
        // Tarjeta real:
        // <div class="source-agenda-event" data-source-instant="2026-11-29T17:00:00+00:00"...>
        //   <button ...><span class="source-agenda-time">17:00</span>
        //   <strong><span class="source-agenda-competition">Super Lig:</span> Fenerbahçe vs BB Erzurumspor</strong>
        //   <span class="source-agenda-count">12</span>
        //   <a class="agenda-source-button" href="/match/slug#source=21151"><small>ESPN 5</small></a> ...
        //   <a class="agenda-open-match" href="/match/slug">Abrir partido</a>
        Pattern card = Pattern.compile(
                "<div\\s+class=[\"']source-agenda-event[\"'][^>]*"
                        + "data-source-instant=[\"']([^\"']+)[\"'][\\s\\S]{0,4000}?"
                        + "<strong[^>]*>([\\s\\S]*?)</strong>[\\s\\S]{0,4000}?"
                        + "<a\\s+class=[\"']agenda-open-match[\"']\\s+href=[\"']([^\"']+)[\"']",
                Pattern.CASE_INSENSITIVE);
        Matcher c = card.matcher(html);
        long now = System.currentTimeMillis();
        while (c.find()) {
            String datetime = c.group(1);
            // FIX: el feed viene en UTC y comparar el string de fecha contra la
            // fecha del dispositivo descartaba partidos del día. Ahora se
            // clasifica en días calendario de Ecuador (ayer / hoy / mañana).
            int offsetEcu = EcuTime.dayOffsetEcu(datetime, now);
            if (offsetEcu != -1 && offsetEcu != 0 && offsetEcu != 1) continue;

            String title = clean(c.group(2));           // "Super Lig: Fenerbahçe vs BB Erzurumspor"
            String href = c.group(3);
            // Separador "competición: equipos" es ": " (dos puntos + espacio):
            // cortar por el primer ':' rompía con títulos que empiezan por hora.
            int colon = title.indexOf(": ");
            String liga = colon > 0 ? title.substring(0, colon).trim() : "Fútbol";
            String teamsText = colon > 0 ? title.substring(colon + 2).trim() : title;
            // Mi Fútbol TV solo muestra fútbol: NBA/NHL/NFL/FIBA/béisbol/pádel fuera.
            if (NON_FOOTBALL.matcher(liga).find()) continue;
            String[] teams = splitTeams(teamsText);
            if (teams == null) continue;
            if (BASEBALL_TEAMS.matcher(teams[0] + " " + teams[1]).find()) continue;
            String absolute = stripFragment(resolve(baseUrl, href));
            if (absolute == null) continue;

            Match match = new Match();
            match.setId(Integer.toHexString(absolute.hashCode()));
            match.setLocal(teams[0]);
            match.setVisitante(teams[1]);
            match.setHora(formatTime(datetime));
            match.setKickoffIso(datetime == null ? "" : datetime);
            match.setLiga(liga);
            match.setPais("Español");
            match.setUrl(absolute);
            match.addLink(absolute);

            // Número de fuentes que anuncia la tarjeta.
            String cardHtml = c.group(0);
            String countText = null;
            Matcher count = SOURCE_COUNT.matcher(cardHtml);
            if (count.find()) {
                countText = count.group(1);
            } else {
                int from = c.end();
                int to = Math.min(html.length(), from + CARD_TAIL_WINDOW);
                if (from < to) {
                    Matcher tail = SOURCE_COUNT.matcher(html.substring(from, to));
                    if (tail.find()) countText = tail.group(1);
                }
            }
            if (countText != null) {
                try {
                    match.setSourceCount(Integer.parseInt(countText));
                } catch (NumberFormatException ignored) {
                    // Sin contador visible: getEffectiveSourceCount() usará los links.
                }
            }

            // Los nombres de canal en español están en los <small> de cada fuente.
            Pattern source = Pattern.compile(
                    "<a[^>]*class=[\"']agenda-source-button[\"'][^>]*href=[\"']([^\"']+)[\"'][^>]*>"
                            + "[\\s\\S]{0,200}?<small>([^<]+)</small>",
                    Pattern.CASE_INSENSITIVE);
            Matcher s = source.matcher(cardHtml);
            while (s.find()) {
                String srcUrl = stripFragment(resolve(baseUrl, s.group(1)));
                if (srcUrl != null) match.addLink(srcUrl + "|" + clean(s.group(2)));
            }
            result.add(match);
        }
    }

    private static String stripFragment(String url) {
        if (url == null) return null;
        int hash = url.indexOf('#');
        return hash >= 0 ? url.substring(0, hash) : url;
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
        if (datetime == null || datetime.isEmpty()) return "";
        // Convertir SIEMPRE a hora Ecuador (UTC-5), no a la hora cruda del feed.
        long ms = EcuTime.parseIso(datetime);
        if (ms >= 0) return EcuTime.horaEcu(ms);
        Pattern iso = Pattern.compile("T(\\d{2}:\\d{2})");
        Matcher m = iso.matcher(datetime.trim());
        return m.find() ? m.group(1) : datetime.trim();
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
                if (existing.getSourceCount() <= 0 && match.getSourceCount() > 0) {
                    existing.setSourceCount(match.getSourceCount());
                }
                if (existing.getKickoffIso().isEmpty() && !match.getKickoffIso().isEmpty()) {
                    existing.setKickoffIso(match.getKickoffIso());
                }
            }
        }
        return out;
    }
}
