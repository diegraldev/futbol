package tv.miptv.max.core.scraper;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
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
     * Fuentes HTML adicionales (configurables desde la app). <b>Vacío a
     * propósito</b>: el 1-dic-2026 {@code futbol-libre.app} pasó a NXDOMAIN
     * global (verificado con 1.1.1.1/8.8.8.8 y desde el propio Fire TV), así que
     * raspar su HTML solo añadía dos fallos de DNS por refresco. La agenda real
     * ya no vive en HTML: {@link DiarySource} la pide al JSON público de los
     * espejos vivos y ESPN rellena el calendario completo (ver más abajo).
     *
     * <p>El campo se mantiene porque el diálogo "Fuentes" lo usa como valor por
     * defecto; si algún día hay una agenda HTML viva, basta con añadirla aquí o
     * guardarla desde la app.</p>
     */
    public static final String[] DEFAULT_SOURCES = {};

    /**
     * Espejo histórico de la API de playback de futbol-libre.app. El dominio
     * murió, así que {@link #resolvePlaybackUrl(String)} queda como
     * compatibilidad para instalaciones antiguas con enlaces guardados.
     */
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
     * Scoreboard público de ESPN. Se usa como segunda opinión porque la agenda
     * de futbol-libre.app re-databa los partidos del día anterior con {@code +24 h}:
     * un partido jugado ayer reaparecía hoy con la misma hora y se pintaba
     * "EN VIVO" (el stream, post-partido). La fuente no expone ninguna marca que
     * delate ese corrimiento, así que la hora se contrasta con ESPN.
     *
     * <p>{@code limit=1000} es imprescindible: sin él la respuesta se corta en
     * 100 eventos y faltan ligas (Brasileirão, Chile, Colombia…).</p>
     */
    private static final String ESPN_SCOREBOARD =
            "https://site.api.espn.com/apis/site/v2/sports/soccer/all/scoreboard"
                    + "?dates=%s&limit=1000";
    /** El corrimiento conocido es de 24 h; 36 h deja margen sin cruzar de día. */
    private static final long ESPN_MAX_DISTANCE_MS = 36L * 60L * 60L * 1000L;
    /** Reajustes finos de hora (p. ej. 19:45 -> 20:00) sin cambiar de día. */
    private static final long ESPN_MAX_REFINE_MS = 6L * 60L * 60L * 1000L;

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

    // ------------------------------------------------------ catálogo curado
    //
    // Mi Fútbol TV solo muestra las competiciones que el usuario ve de verdad.
    // Hasta el 1-dic-2026 la agenda pintaba TODO lo que publicaban las fuentes
    // (copas de Chipre/Estonia/Holanda, National League inglesa, ligas
    // femeninas y sub-20…): cientos de cards sin fuentes que enterraban los
    // partidos jugables. El catálogo se cierra con dos capas:
    //   1. El slug EXACTO de ESPN (`eng.1`, `esp.copa_del_rey`, …), que llega
    //      en los enlaces del evento (`.../league/eng.1`).
    //   2. Patrones de nombre para las agendas en español (DiarySource y
    //      StreamxSource, que no publican slugs).
    // Cualquier competición que no pase estas dos capas no llega a la UI.

    /** Slugs de ESPN del catálogo curado (lista blanca, coincidencia exacta). */
    private static final Set<String> ALLOWED_SLUGS = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    // Inglaterra: Premier League + copas domésticas
                    "eng.1", "eng.fa", "eng.league_cup",
                    // España
                    "esp.1", "esp.copa_del_rey", "esp.super_cup",
                    // Italia
                    "ita.1", "ita.coppa_italia", "ita.super_cup",
                    // Alemania
                    "ger.1", "ger.dfb_pokal", "ger.super_cup",
                    // Francia
                    "fra.1", "fra.coupe_de_france", "fra.super_cup",
                    // Competiciones europeas de clubes
                    "uefa.champions", "uefa.europa", "uefa.europa.conf", "uefa.super_cup",
                    // Américas
                    "usa.1", "concacaf.leagues.cup",
                    "conmebol.libertadores", "conmebol.sudamericana", "conmebol.recopa",
                    "ecu.1", "arg.1", "arg.copa", "arg.copa_de_la_superliga",
                    "arg.supercopa", "arg.trofeo_de_la_campeones",
                    // Selecciones / FIFA
                    "fifa.world", "conmebol.america", "uefa.euro", "uefa.euroq",
                    "uefa.nations", "concacaf.nations.league", "concacaf.gold",
                    "concacaf.gold_qual", "fifa.friendly", "global.finalissima")));

    /**
     * Familias de slug que cambian por confederación: las clasificatorias al
     * Mundial ({@code fifa.worldq.uefa}, {@code .conmebol}, {@code .concacaf}…).
     * {@code fifa.world} NO es prefijo: el Mundial U-17 ({@code fifa.world.u17})
     * queda fuera por la lista exacta.
     */
    private static final String[] ALLOWED_SLUG_PREFIXES = {"fifa.worldq."};

    /**
     * Nombres de competición permitidos. Se aplican sobre el nombre
     * normalizado (minúsculas y sin acentos), no sobre el slug, así que cubren
     * tanto la agenda en español ("Copa de Alemania", "Liga Profesional") como
     * los {@code altGameNote} ingleses de ESPN.
     */
    private static final Pattern ALLOWED_NAME = Pattern.compile(
            "(?i)("
                    // Inglaterra
                    + "premier league|\\bepl\\b|fa cup|copa fa|carabao|efl cup|league cup|"
                    + "copa de la liga inglesa|"
                    // España e Italia
                    + "laliga|la liga|copa del rey|supercopa de espana|supercopa espana|"
                    + "serie a|coppa italia|copa de italia|copa italia|supercoppa|"
                    + "supercopa de italia|"
                    // Alemania y Francia
                    + "bundesliga|dfb.?pokal|copa de alemania|dfb-?supercup|"
                    + "supercopa de alemania|"
                    + "ligue 1|coupe de france|copa de francia|trophee des champions|"
                    + "supercopa de francia|"
                    // UEFA
                    + "champions league|liga de campeones|copa de europa|"
                    + "europa league|liga europa|conference league|conferencia|"
                    + "supercopa de europa|uefa super cup|"
                    // Américas
                    + "\\bmls\\b|major league soccer|leagues cup|mls cup|"
                    + "ligapro|liga pro|serie a ecuador|copa ecuador|"
                    + "liga profesional|primera division|torneo betano|copa argentina|"
                    + "copa de la liga|copa de la superliga|"
                    + "libertadores|sudamericana|recopa|"
                    // Selecciones
                    + "mundial|world cup|copa del mundo|eliminatorias|clasificatorias|"
                    + "copa america|eurocopa|\\beuro\\b|uefa euro|nations league|"
                    + "liga de naciones|gold cup|copa oro|amistos|friendly|fecha fifa|"
                    + "finalissima"
                    + ")");

    /**
     * Marcas que descartan un nombre aunque contenga una competición del
     * catálogo: sub-17/20/23, femenino, reservas, filiales (II/B), segundas
     * divisiones y ligas de otros países que usan el mismo nombre comercial
     * ("Serie A" de Brasil, "Liga Profesional" de Bolivia…).
     */
    private static final Pattern EXCLUDED_NAME = Pattern.compile(
            "(?i)("
                    + "\\bw\\b|women|nwsl|wsl|femenil|femenin|feminin|"
                    + "\\bu-?1[5-9]\\b|\\bu-?2[0-3]\\b|sub-?1[5-9]|sub-?2[0-3]|"
                    + "juvenil|youth|academy|cantera|"
                    + "reserve|reservas|\\bii\\b|\\bb\\b|next pro|"
                    + "championship|league one|league two|national league|"
                    + "premier league 2|serie b|serie c|serie d|"
                    + "2\\.? ?bundesliga|bundesliga 2|ligue 2|segunda|smartbank|"
                    + "expansion|ascenso|primera b|primera nacional|primera a|"
                    + "brasil|brazil|brasileir|liga mx|mexican|"
                    + "colombia|colombian|chile|chilen|peru|peruvian|uruguay|"
                    + "paraguay|bolivia|venezuela|caribe|caribbean|"
                    + "\\bafc\\b|\\bcaf\\b|"
                    + "knvb|eredivisie|scottish|spfl|indian|super lig|"
                    + "de clubes|clubes del mundo|club world|intercontinental"
                    + ")");

    private AgendaScraper() {
    }

    /**
     * ¿La competición pertenece al catálogo curado del usuario?
     *
     * @param liga     nombre visible de la competición (agenda en español)
     * @param espnSlug slug exacto de ESPN ({@code eng.1}) o {@code null}/"" si
     *                 la fuente no lo publica
     */
    public static boolean isAllowedCompetition(String liga, String espnSlug) {
        String slug = normalizeSlug(espnSlug);
        if (!slug.isEmpty()) {
            if (ALLOWED_SLUGS.contains(slug)) return true;
            for (String prefix : ALLOWED_SLUG_PREFIXES) {
                if (slug.startsWith(prefix)) return true;
            }
            // La fuente SÍ dice de qué competición se trata y no está en el
            // catálogo: se descarta aunque el nombre suene parecido.
            return false;
        }
        String name = flat(liga);
        if (name.isEmpty()) return false;
        if (EXCLUDED_NAME.matcher(name).find()) return false;
        return ALLOWED_NAME.matcher(name).find();
    }

    /** Minúsculas, sin acentos y con espacios simples (para comparar nombres). */
    private static String flat(String value) {
        if (value == null) return "";
        String s = Normalizer.normalize(value, Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "");
        s = s.toLowerCase(Locale.US).replace('&', ' ');
        return WS.matcher(s).replaceAll(" ").trim();
    }

    /** "liga pro" como palabras completas (que no case con "liga profesional"). */
    private static final Pattern LIGA_PRO_WORD =
            Pattern.compile("(^|[^a-z0-9])liga pro([^a-z0-9]|$)");

    /** Slug de ESPN en minúsculas y sin espacios; "" si no hay. */
    private static String normalizeSlug(String slug) {
        if (slug == null) return "";
        String s = slug.trim().toLowerCase(Locale.US);
        int query = s.indexOf('?');
        if (query >= 0) s = s.substring(0, query);
        return s;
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
        EcuTime.Estado estado = EcuTime.clasificar(m, now).estado;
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
        if (l.contains("mls") || l.contains("major league soccer") || l.contains("leagues cup")) return 9;
        if (l.contains("mundial") || l.contains("world cup") || l.contains("eliminatoria")
                || l.contains("eurocopa") || l.contains("copa america")
                || l.contains("nations") || l.contains("amistos")
                || l.contains("finalissima") || l.contains("gold cup")) return 10;
        if (l.contains("brasil") || l.contains("brasileir") || l.contains("brasileirão")) return 9;
        if (l.contains("mexico") || l.contains("méxico") || l.contains("liga mx")) return 10;
        // Copas domésticas (FA Cup, Copa del Rey, Coppa Italia…).
        if (l.contains("copa") || l.contains("cup") || l.contains("pokal")
                || l.contains("coupe")) return 11;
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
     *
     * <p>Desde el 1-dic-2026 la agenda tiene tres carriles independientes que se
     * ejecutan a la vez:</p>
     * <ol>
     *   <li>{@link DiarySource}: JSON público de los espejos vivos. Es el único
     *       que trae <em>embeds jugables</em> por partido.</li>
     *   <li>ESPN (scoreboard): calendario completo del día con horas reales.
     *       No trae streams, pero garantiza que la agenda nunca quede vacía
     *       mientras haya internet.</li>
     *   <li>Fuentes HTML configuradas por el usuario (si las hay).</li>
     * </ol>
     */
    public static List<Match> scrapeAll() {
        return scrapeAll(DEFAULT_SOURCES);
    }

    /** Un carril de scraping: etiqueta para el log + el trabajo en sí. */
    private static final class Lane {
        final String label;
        final Callable<List<Match>> body;

        Lane(String label, Callable<List<Match>> body) {
            this.label = label;
            this.body = body;
        }
    }

    public static List<Match> scrapeAll(String[] sources) {
        final List<Match> all = new ArrayList<>();
        List<String> urls = new ArrayList<>();
        if (sources != null) {
            for (String source : sources) {
                if (source == null) continue;
                String url = source.trim();
                if (!url.isEmpty() && !urls.contains(url)) {
                    urls.add(url);
                }
            }
        }

        List<Lane> lanes = new ArrayList<>();
        final EspnWindow espn = new EspnWindow();
        final long now = System.currentTimeMillis();
        lanes.add(new Lane("diario-json", new Callable<List<Match>>() {
            @Override public List<Match> call() {
                return DiarySource.fetch();
            }
        }));
        lanes.add(new Lane("streamx-agenda", new Callable<List<Match>>() {
            @Override public List<Match> call() {
                return StreamxSource.fetch();
            }
        }));
        lanes.add(new Lane("espn-agenda", new Callable<List<Match>>() {
            @Override public List<Match> call() {
                return espn.load(now);
            }
        }));
        for (final String url : urls) {
            lanes.add(new Lane(url, new Callable<List<Match>>() {
                @Override public List<Match> call() throws Exception {
                    return scrapeSource(url);
                }
            }));
        }

        int threads = Math.min(MAX_THREADS, lanes.size());
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<Future<List<Match>>> futures = new ArrayList<>(lanes.size());
        try {
            for (final Lane lane : lanes) {
                futures.add(pool.submit(new Callable<List<Match>>() {
                    @Override
                    public List<Match> call() {
                        try {
                            List<Match> matches = lane.body.call();
                            Log.i(TAG, "Carril " + lane.label + " -> "
                                    + (matches == null ? 0 : matches.size()) + " partidos");
                            return matches == null ? new ArrayList<Match>() : matches;
                        } catch (Exception e) {
                            Log.w(TAG, "Carril fallido: " + lane.label
                                    + " (" + e.getMessage() + ")");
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
        // Segunda opinión externa: corrige el corrimiento de +24 h de la fuente
        // (reutiliza el MISMO scoreboard que ya trajo la agenda de ESPN: 3
        // peticiones por refresco en vez de 6) y sólo después se deduplica.
        verifyWithEspn(all, espn.games());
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

    /** Mi Fútbol TV = solo fútbol y solo el catálogo curado del usuario. */
    static List<Match> filterFootball(List<Match> input) {
        List<Match> out = new ArrayList<>(input.size());
        for (Match match : input) {
            if (!isFootballEvent(match)) {
                Log.d(TAG, "Descartado (no fútbol): " + match.getLiga() + " · " + match.getTitle());
                continue;
            }
            if (!isAllowedCompetition(match.getLiga(), null)) {
                Log.d(TAG, "Descartado (fuera del catálogo): " + match.getLiga()
                        + " · " + match.getTitle());
                continue;
            }
            match.setLiga(canonicalLeague(match.getLiga()));
            out.add(match);
        }
        return out;
    }

    /**
     * Filtra y ordena una lista ya construida. Se usa con la caché de
     * {@code SharedPreferences}, que puede venir de una versión anterior con
     * ligas fuera del catálogo (copas de Chipre, KNVB, femeninos…).
     */
    public static List<Match> filterCatalog(List<Match> matches) {
        List<Match> out = filterFootball(matches == null ? new ArrayList<Match>() : matches);
        sortByLeague(out);
        return out;
    }

    /**
     * Nombre canónico de cada competición del catálogo.
     *
     * <p>La misma copa llega como "Copa de Alemania" (agenda en español),
     * "German Cup" (ESPN) y "DFB-Pokal" (slug de ESPN). Sin unificar, la card,
     * el chip de liga y el orden por prestigio dependían de qué fuente hubiera
     * ganado la fusión.</p>
     */
    static String canonicalLeague(String liga) {
        String key = flat(liga);
        if (key.isEmpty()) return liga;
        // Inglaterra
        if (key.contains("fa cup") || key.contains("copa fa")) return "FA Cup";
        if (key.contains("carabao") || key.contains("efl cup")
                || key.contains("league cup") || key.contains("copa de la liga inglesa")) {
            return "EFL Cup";
        }
        if (key.contains("premier league") || key.contains("epl")) return "Premier League";
        // España
        if (key.contains("copa del rey")) return "Copa del Rey";
        if (key.contains("supercopa de espana") || key.contains("supercopa espana")) {
            return "Supercopa de España";
        }
        if (key.contains("laliga") || key.contains("la liga")) return "LaLiga";
        // Italia
        if (key.contains("coppa italia") || key.contains("copa de italia")
                || key.contains("copa italia") || key.contains("italian cup")) {
            return "Coppa Italia";
        }
        if (key.contains("supercoppa") || key.contains("supercopa de italia")) {
            return "Supercoppa Italiana";
        }
        // Ecuador antes que "Serie A" (su liga se llama LigaPro Serie A) y
        // antes que Argentina: "liga profesional" NO es "liga pro".
        if (key.contains("ligapro") || LIGA_PRO_WORD.matcher(key).find()
                || key.contains("serie a ecuador") || key.contains("copa ecuador")) {
            return "LigaPro Ecuador";
        }
        if (key.contains("serie a")) return "Serie A";
        // Alemania
        if (key.contains("dfb") && key.contains("pokal")) return "DFB-Pokal";
        if (key.contains("copa de alemania") || key.contains("german cup")) return "DFB-Pokal";
        if (key.contains("dfb") && key.contains("supercup")) return "DFL-Supercup";
        if (key.contains("supercopa de alemania")) return "DFL-Supercup";
        if (key.contains("bundesliga")) return "Bundesliga";
        // Francia
        if (key.contains("coupe de france") || key.contains("copa de francia")
                || key.contains("french cup")) {
            return "Coupe de France";
        }
        if (key.contains("trophee des champions") || key.contains("supercopa de francia")) {
            return "Trophée des Champions";
        }
        if (key.contains("ligue 1")) return "Ligue 1";
        // Europa
        if (key.contains("champions league") || key.contains("liga de campeones")) {
            return "Champions League";
        }
        if (key.contains("europa league") || key.contains("liga europa")
                || key.contains("europa league")) {
            return "Europa League";
        }
        if (key.contains("conference league") || key.contains("conferencia")) {
            return "Conference League";
        }
        if (key.contains("supercopa de europa") || key.contains("uefa super cup")) {
            return "Supercopa de Europa";
        }
        // Américas
        if (key.contains("leagues cup")) return "Leagues Cup";
        if (key.contains("mls") || key.contains("major league soccer")) return "MLS";
        if (key.contains("libertadores")) return "Copa Libertadores";
        if (key.contains("sudamericana")) return "Copa Sudamericana";
        if (key.contains("recopa")) return "Recopa Sudamericana";
        if (key.contains("copa argentina")) return "Copa Argentina";
        if (key.contains("copa de la liga") || key.contains("copa de la superliga")) {
            return "Copa de la Liga";
        }
        if (key.contains("liga profesional") || key.contains("argentina")) {
            return "Liga Profesional";
        }
        // Selecciones
        if (key.contains("eliminatoria") || key.contains("clasificatoria")
                || key.contains("world cup qualifying")) {
            return "Eliminatorias Mundial";
        }
        if (key.contains("mundial") || key.contains("world cup")) return "Mundial";
        if (key.contains("copa america")) return "Copa América";
        if (key.contains("eurocopa") || key.contains("uefa euro")
                || key.contains("euro ")) {
            return "Eurocopa";
        }
        if (key.contains("nations league") || key.contains("liga de naciones")) {
            return "Nations League";
        }
        if (key.contains("gold cup") || key.contains("copa oro")) return "Gold Cup";
        if (key.contains("finalissima")) return "Finalissima";
        if (key.contains("amistos") || key.contains("friendly")) {
            return "Amistoso Internacional";
        }
        return liga;
    }

    static boolean isFootballEvent(Match match) {
        if (match == null) return false;
        String liga = match.getLiga() == null ? "" : match.getLiga();
        String teams = (match.getLocal() == null ? "" : match.getLocal()) + " "
                + (match.getVisitante() == null ? "" : match.getVisitante());
        if (NON_FOOTBALL.matcher(liga).find()) return false;
        if (BASEBALL_TEAMS.matcher(teams).find()) return false;
        return true;
    }

    /**
     * Parser de las tarjetas reales de futbol-libre.app (verificado 30-nov-2026).
     *
     * <p>Se trocea el HTML por el inicio de cada tarjeta en lugar de usar un
     * único regex con {@code [\s\S]{0,4000}?}: las filas de resultado no tienen
     * {@code <a class="agenda-open-match">} y el regex anterior se "tragaba" la
     * tarjeta siguiente, generando duplicados con hora y enlace cruzados.</p>
     *
     * <p>Atributos relevantes:</p>
     * <ul>
     *   <li>{@code data-source-instant}: hora de inicio real, ISO 8601 en UTC.</li>
     *   <li>{@code data-lifecycle-expires-at}: epoch <b>segundos</b> en que la
     *       fuente saca el evento del aire → de ahí en adelante NO hay partido.</li>
     *   <li>{@code data-terminal-expires-at}: presente sólo en filas de
     *       resultado ("Cagliari 0 – 1 Milan"), sin fuentes reproducibles.</li>
     *   <li>{@code hidden}: lo llevan <b>las 54 tarjetas</b>; sólo es un
     *       placeholder que el JS del sitio quita al cargar. NO significa
     *       "caducado" (usarlo dejaría la agenda vacía).</li>
     * </ul>
     */
    private static void parseFutbolLibreApp(String html, String baseUrl, List<Match> result) {
        Pattern cardStart = Pattern.compile(
                "<div\\b[^>]*class=[\"'][^\"']*source-agenda-event[^\"']*[\"'][^>]*>",
                Pattern.CASE_INSENSITIVE);
        Matcher cards = cardStart.matcher(html);
        List<int[]> spans = new ArrayList<>();
        while (cards.find()) {
            spans.add(new int[]{cards.start(), cards.end()});
        }
        long now = System.currentTimeMillis();
        Pattern sourcePattern = Pattern.compile(
                "<a[^>]*class=[\"']agenda-source-button[\"'][^>]*href=[\"']([^\"']+)[\"'][^>]*>"
                        + "[\\s\\S]{0,200}?<small>([^<]+)</small>",
                Pattern.CASE_INSENSITIVE);
        Pattern openPattern = Pattern.compile(
                "<a[^>]*class=[\"']agenda-open-match[\"'][^>]*href=[\"']([^\"']+)[\"']",
                Pattern.CASE_INSENSITIVE);
        Pattern strongPattern = Pattern.compile("<strong[^>]*>([\\s\\S]*?)</strong>",
                Pattern.CASE_INSENSITIVE);
        Pattern timePattern = Pattern.compile(
                "<time\\b[^>]*datetime=[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE);

        for (int i = 0; i < spans.size(); i++) {
            int[] span = spans.get(i);
            String tag = html.substring(span[0], span[1]);
            int end = i + 1 < spans.size() ? spans.get(i + 1)[0]
                    : Math.min(html.length(), span[1] + CARD_TAIL_WINDOW);
            String cardHtml = html.substring(span[0], end);

            String datetime = attr(tag, "data-source-instant");
            if (datetime == null && cardHtml.length() > span[1] - span[0]) {
                Matcher t = timePattern.matcher(cardHtml);
                if (t.find()) datetime = t.group(1);
            }
            if (datetime == null) continue;

            // Filas de resultado / terminales: sin fuentes reproducibles.
            if (attr(tag, "data-terminal-expires-at") != null) continue;

            long lifecycle = epochSeconds(attr(tag, "data-lifecycle-expires-at"));
            long terminal = epochSeconds(attr(tag, "data-terminal-expires-at"));
            long expiresAt = 0L;
            if (lifecycle > 0 && terminal > 0) expiresAt = Math.min(lifecycle, terminal);
            else expiresAt = Math.max(lifecycle, terminal);

            String title = "";
            Matcher st = strongPattern.matcher(cardHtml);
            if (st.find()) title = clean(st.group(1));
            if (title.isEmpty()) continue;

            // "Championship: Swansea City vs Cardiff City" -> liga + equipos.
            int colon = title.indexOf(": ");
            String liga = colon > 0 ? title.substring(0, colon).trim() : "Fútbol";
            String teamsText = colon > 0 ? title.substring(colon + 2).trim() : title;
            if (NON_FOOTBALL.matcher(liga).find()) continue;

            // Marcador dentro del título ("Cagliari 0 – 1 AC Milan") = resultado.
            if (title.matches(".*\\d\\s*[–-]\\s*\\d.*")) continue;

            String[] teams = splitTeams(teamsText);
            if (teams == null) continue;
            if (BASEBALL_TEAMS.matcher(teams[0] + " " + teams[1]).find()) continue;

            String absolute = null;
            Matcher om = openPattern.matcher(cardHtml);
            if (om.find()) absolute = stripFragment(resolve(baseUrl, om.group(1)));
            if (absolute == null) {
                Matcher sb = sourcePattern.matcher(cardHtml);
                if (sb.find()) absolute = stripFragment(resolve(baseUrl, sb.group(1)));
            }
            if (absolute == null) continue;

            // Rango de días: sólo ayer/hoy/mañana (UTC del feed -> calendario ECU).
            int offsetEcu = EcuTime.dayOffsetEcu(datetime, now);
            if (offsetEcu != -1 && offsetEcu != 0 && offsetEcu != 1) continue;

            Match match = new Match();
            match.setId(Integer.toHexString(absolute.hashCode()));
            match.setLocal(teams[0]);
            match.setVisitante(teams[1]);
            match.setHora(formatTime(datetime));
            match.setKickoffIso(datetime);
            match.setLiga(liga);
            match.setPais("Español");
            match.setUrl(absolute);
            match.setExpiresAtMs(expiresAt);
            match.addLink(absolute);
            if (expiresAt > 0 && now >= expiresAt) match.setFinalizado(true);

            // Número de fuentes que anuncia la tarjeta.
            Matcher count = SOURCE_COUNT.matcher(cardHtml);
            if (count.find()) {
                try {
                    match.setSourceCount(Integer.parseInt(count.group(1)));
                } catch (NumberFormatException ignored) {
                    // Sin contador: getEffectiveSourceCount() usará los links.
                }
            }

            // Nombres de canal en español: los <small> de cada fuente.
            Matcher s = sourcePattern.matcher(cardHtml);
            while (s.find()) {
                String srcUrl = stripFragment(resolve(baseUrl, s.group(1)));
                if (srcUrl != null) match.addLink(srcUrl + "|" + clean(s.group(2)));
            }
            result.add(match);
        }
    }

    /** Valor de un atributo HTML dentro de una etiqueta, o {@code null}. */
    private static String attr(String tag, String name) {
        if (tag == null || name == null) return null;
        Matcher m = Pattern.compile("\\b" + Pattern.quote(name) + "\\s*=\\s*[\"']([^\"']*)[\"']")
                .matcher(tag);
        return m.find() ? m.group(1) : null;
    }

    /** {@code "1796082901"} -> 1796082901000 ms; 0 si no es un epoch válido. */
    private static long epochSeconds(String value) {
        if (value == null) return 0L;
        try {
            long seconds = Long.parseLong(value.trim());
            return seconds > 1000000000L ? seconds * 1000L : 0L;
        } catch (NumberFormatException e) {
            return 0L;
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

    /**
     * Fusiona las tarjetas que describen el MISMO partido.
     *
     * <p>Antes la clave era {@code local|visitante|día}: en cuanto una fuente
     * invertía el orden ("Ipswich Town at Coventry City") o usaba otro nombre
     * ("Bayern München" vs "Bayern Munich", "Borussia M'gladbach" vs
     * "Borussia Mönchengladbach") el partido con stream de {@link DiarySource}
     * y el de ESPN entraban como DOS cards: una jugable y otra "Sin fuentes".
     * Ahora la comparación es difusa (equipos parecidos + hasta 6 h de
     * diferencia) y la card final conserva las fuentes de un lado y la hora
     * exacta/estado del otro.</p>
     */
    private static List<Match> deduplicate(List<Match> input) {
        List<Match> out = new ArrayList<>();
        for (Match match : input) {
            int index = indexOfSame(out, match);
            if (index < 0) {
                out.add(match);
                continue;
            }
            Match existing = out.get(index);
            // Manda la tarjeta que sí tiene proveedores: conservamos sus links
            // y el enlace que abre el reproductor.
            boolean keepNew = match.isPlayable() && !existing.isPlayable();
            Match keep = keepNew ? match : existing;
            Match drop = keepNew ? existing : match;
            mergeInto(keep, drop);
            if (keepNew) out.set(index, match);
        }
        return out;
    }

    /** Índice del partido ya listado que corresponde a {@code match}, o -1. */
    private static int indexOfSame(List<Match> seen, Match match) {
        for (int i = 0; i < seen.size(); i++) {
            if (sameMatch(seen.get(i), match)) return i;
        }
        return -1;
    }

    /** Inicio del partido en ms, o {@code 0} si la tarjeta no trae fecha ISO. */
    private static long startMs(Match match) {
        long ms = EcuTime.parseIso(match.getKickoffIso());
        return ms < 0 ? 0L : ms;
    }

    /**
     * ¿Dos tarjetas hablan del mismo partido? Exige equipos claramente
     * parecidos (en el mismo orden o cruzados) y horas compatibles: con más de
     * 6 h de diferencia son partidos distintos del mismo día.
     */
    private static boolean sameMatch(Match a, Match b) {
        long ta = startMs(a);
        long tb = startMs(b);
        if (ta > 0 && tb > 0) {
            if (Math.abs(ta - tb) > ESPN_MAX_REFINE_MS) return false;
        } else {
            // Sin hora ISO en alguno: exigimos la misma hora de pared.
            String ha = a.getHora() == null ? "" : a.getHora().trim();
            String hb = b.getHora() == null ? "" : b.getHora().trim();
            if (!ha.isEmpty() && !hb.isEmpty() && !ha.equals(hb)) return false;
        }
        double straight = Math.min(
                teamSim(normTeam(a.getLocal()), normTeam(b.getLocal())),
                teamSim(normTeam(a.getVisitante()), normTeam(b.getVisitante())));
        double crossed = Math.min(
                teamSim(normTeam(a.getLocal()), normTeam(b.getVisitante())),
                teamSim(normTeam(a.getVisitante()), normTeam(b.getLocal())));
        return Math.max(straight, crossed) >= 0.8d;
    }

    /** Vuelca en {@code keep} los datos que aporta {@code drop}. */
    private static void mergeInto(Match keep, Match drop) {
        for (String link : drop.getLinks()) {
            keep.addLink(link);
        }
        if (keep.getSourceCount() <= 0 && drop.getSourceCount() > 0) {
            keep.setSourceCount(drop.getSourceCount());
        }
        if ((keep.getUrl() == null || keep.getUrl().isEmpty())
                && drop.getUrl() != null && !drop.getUrl().isEmpty()) {
            keep.setUrl(drop.getUrl());
        }
        if (drop.getExpiresAtMs() > 0
                && (keep.getExpiresAtMs() <= 0 || drop.getExpiresAtMs() < keep.getExpiresAtMs())) {
            keep.setExpiresAtMs(drop.getExpiresAtMs());
        }
        if (drop.isFinalizado()) keep.setFinalizado(true);
        // Hora: la exacta de ESPN manda sobre la estimada de la agenda.
        boolean dropIsEspn = isEspnCard(drop);
        long keepStart = startMs(keep);
        long dropStart = startMs(drop);
        if (keepStart <= 0 && dropStart > 0) {
            keep.setKickoffIso(drop.getKickoffIso());
            keep.setHora(drop.getHora());
        } else if (dropIsEspn && dropStart > 0 && dropStart != keepStart
                && Math.abs(dropStart - keepStart) <= ESPN_MAX_REFINE_MS) {
            keep.setKickoffIso(drop.getKickoffIso());
            keep.setHora(drop.getHora());
        }
        // Nombre de competición: preferimos el que no sea genérico.
        String keepLiga = keep.getLiga() == null ? "" : keep.getLiga().trim();
        String dropLiga = drop.getLiga() == null ? "" : drop.getLiga().trim();
        if ((keepLiga.isEmpty() || "futbol".equals(flat(keepLiga))) && !dropLiga.isEmpty()) {
            keep.setLiga(dropLiga);
        }
        if ((keep.getPais() == null || keep.getPais().isEmpty())
                && drop.getPais() != null && !drop.getPais().isEmpty()) {
            keep.setPais(drop.getPais());
        }
    }

    /** {@code true} si la tarjeta viene del calendario de ESPN (sin streams). */
    private static boolean isEspnCard(Match match) {
        String id = match.getId() == null ? "" : match.getId();
        return id.startsWith("espn-");
    }

    // ------------------------------------------------- verificación con ESPN
    //
    // futbol-libre.app re-databa a diario los partidos del día anterior con
    // "+24 h" (misma hora del reloj, fecha nueva). Como la fuente no deja
    // ninguna marca de ese corrimiento, la hora se contrasta con el scoreboard
    // público de ESPN: si ESPN tiene el mismo partido y ya terminó, es
    // FINALIZADO y se recupera la fecha verdadera. Si ESPN no responde, no se
    // toca nada (fail-open: se comporta como antes del parche).

    /** Un evento del scoreboard de ESPN, ya normalizado. */
    private static final class EspnGame {
        final String id;
        final String home;
        final String away;
        final String homeKey;
        final String awayKey;
        final String league;
        final long startMs;
        final boolean finished;

        EspnGame(String id, String home, String away, String league,
                 long startMs, boolean finished) {
            this.id = id == null ? "" : id;
            this.home = home;
            this.away = away;
            this.homeKey = normTeam(home);
            this.awayKey = normTeam(away);
            this.league = league == null ? "" : league;
            this.startMs = startMs;
            this.finished = finished;
        }
    }

    /**
     * Corrige fecha/estado de los partidos con la verdad de ESPN.
     *
     * <p>Se reutiliza el scoreboard de ayer/hoy/mañana que ya descargó
     * {@link EspnWindow}: antes se pedía dos veces (6 peticiones por refresco en
     * un Fire TV de 1,5 GB) y ahora son tres.</p>
     *
     * <p>Se usan tres días UTC alrededor de "ahora - 12 h" porque el día
     * calendario UTC no coincide con el de Ecuador: a partir de las 19:00 (UTC-5)
     * en UTC ya es mañana. Con un solo día se quedaban sin corregir justo los
     * partidos del día anterior, que es el caso que nos ocupa.</p>
     */
    private static void verifyWithEspn(List<Match> matches, List<EspnGame> games) {
        if (matches == null || matches.isEmpty()) return;
        if (games == null || games.isEmpty()) {
            Log.w(TAG, "ESPN sin datos: se mantiene la hora de la fuente");
            return;
        }
        Log.i(TAG, "ESPN: " + games.size() + " eventos indexados");

        int corregidos = 0;
        for (Match match : matches) {
            long claimed = kickoffMs(match);
            if (claimed <= 0) continue;

            EspnGame best = null;
            double bestScore = 0d;
            long bestDistance = Long.MAX_VALUE;
            String local = normTeam(match.getLocal());
            String visitante = normTeam(match.getVisitante());
            for (EspnGame game : games) {
                long distance = Math.abs(game.startMs - claimed);
                if (distance > ESPN_MAX_DISTANCE_MS) continue;
                // Ambos equipos deben coincidir (no basta el promedio): un
                // falso positivo aquí marcaría un partido legítimo como
                // FINALIZADO.
                double straight = Math.min(teamSim(local, game.homeKey),
                        teamSim(visitante, game.awayKey));
                double crossed = Math.min(teamSim(local, game.awayKey),
                        teamSim(visitante, game.homeKey));
                double score = Math.max(straight, crossed);
                if (score < 0.8d) continue;
                if (score > bestScore || (score == bestScore && distance < bestDistance)) {
                    best = game;
                    bestScore = score;
                    bestDistance = distance;
                }
            }
            if (best == null) continue;

            if (best.finished) {
                match.setFinalizado(true);
                corregidos++;
            }
            boolean mover = best.finished || bestDistance <= ESPN_MAX_REFINE_MS;
            if (mover && best.startMs != claimed) {
                match.setKickoffIso(EcuTime.isoUtc(best.startMs));
                match.setHora(EcuTime.horaEcu(best.startMs));
            }
        }
        if (corregidos > 0) {
            Log.i(TAG, "ESPN: " + corregidos + " partidos ya jugados (la fuente los daba por hoy)");
        }
    }

    /** Scoreboard de ESPN para un instante dado. Nunca lanza. */
    private static List<EspnGame> fetchEspn(long instantMs) {
        List<EspnGame> games = new ArrayList<>();
        String day = EcuTime.fechaUtc(instantMs).replace("-", "");
        if (day.length() != 8) return games;
        try {
            String json = Http.get().getJson(String.format(ESPN_SCOREBOARD, day), null);
            if (json == null || json.isEmpty()) return games;
            JSONObject root = new JSONObject(json);
            JSONArray events = root.optJSONArray("events");
            if (events == null) return games;
            for (int i = 0; i < events.length(); i++) {
                JSONObject event = events.optJSONObject(i);
                if (event == null) continue;
                long start = EcuTime.parseIso(event.optString("date", ""));
                if (start <= 0) continue;

                JSONArray competitions = event.optJSONArray("competitions");
                JSONObject competition = competitions == null ? null : competitions.optJSONObject(0);
                if (competition == null) continue;

                boolean finished = false;
                JSONObject status = competition.optJSONObject("status");
                if (status != null) {
                    JSONObject type = status.optJSONObject("type");
                    if (type != null) {
                        String state = type.optString("state", "");
                        finished = "post".equalsIgnoreCase(state)
                                || type.optBoolean("completed", false);
                    }
                }

                String home = null;
                String away = null;
                JSONArray competitors = competition.optJSONArray("competitors");
                if (competitors != null) {
                    for (int k = 0; k < competitors.length(); k++) {
                        JSONObject competitor = competitors.optJSONObject(k);
                        if (competitor == null) continue;
                        JSONObject team = competitor.optJSONObject("team");
                        if (team == null) continue;
                        String name = team.optString("displayName", team.optString("name", ""));
                        if (name.isEmpty()) continue;
                        if ("home".equalsIgnoreCase(competitor.optString("homeAway", ""))) {
                            home = name;
                        } else {
                            away = name;
                        }
                    }
                }
                if (home == null || away == null) {
                    String name = event.optString("name", "");
                    int at = name.indexOf(" at ");
                    if (at > 0) {
                        away = name.substring(0, at).trim();
                        home = name.substring(at + 4).trim();
                    }
                }
                if (home == null || away == null) continue;

                String slug = espnSlugFromEvent(event);
                String league = espnLeagueName(slug, competition, event);
                // Catálogo curado: una copa de Chipre o la National League
                // inglesa ni siquiera entra en la agenda. Se comprueba el
                // nombre CRUDO además del traducido para no perder las marcas
                // que descartan (femenino, sub-17…) al traducir.
                String rawLeague = competition.optString("altGameNote", "").trim();
                if ((!rawLeague.isEmpty() && !isAllowedCompetition(rawLeague, slug))
                        || !isAllowedCompetition(league, slug)) {
                    Log.d(TAG, "ESPN descartado (fuera del catálogo): " + league
                            + " [" + slug + "] " + away + " @ " + home);
                    continue;
                }

                games.add(new EspnGame(event.optString("id", ""), home, away,
                        league, start, finished));
            }
        } catch (Throwable t) {
            Log.w(TAG, "ESPN no disponible (" + day + "): " + t.getMessage());
        }
        return games;
    }

    /**
     * Slug de liga de ESPN ({@code eng.1}, {@code esp.copa_del_rey}…).
     *
     * <p>{@code /soccer/all/scoreboard} no expone {@code competitions[].league},
     * pero <b>sí</b> incrusta el slug en los enlaces del evento
     * ({@code .../team-stats/_/gameId/401879221/league/eng.1}), y es el dato
     * fiable: {@code season.slug} solo trae la ronda ("second-round") o un
     * identificador propio ("2026-27-english-premier-league").</p>
     */
    private static String espnSlugFromEvent(JSONObject event) {
        if (event == null) return "";
        JSONArray links = event.optJSONArray("links");
        if (links != null) {
            for (int i = 0; i < links.length(); i++) {
                JSONObject link = links.optJSONObject(i);
                if (link == null) continue;
                Matcher m = ESPN_LEAGUE_IN_LINK.matcher(link.optString("href", ""));
                if (m.find()) return normalizeSlug(m.group(1));
            }
        }
        return "";
    }

    /** {@code ".../league/eng.1"} -> {@code eng.1}. */
    private static final Pattern ESPN_LEAGUE_IN_LINK =
            Pattern.compile("/league/([a-z0-9_.\\-]+)");

    /** Slugs curados -> nombre limpio en español (el que pinta la card). */
    private static final Map<String, String> LEAGUE_NAMES = buildLeagueNames();

    private static Map<String, String> buildLeagueNames() {
        Map<String, String> m = new LinkedHashMap<>();
        // Inglaterra
        m.put("eng.1", "Premier League");
        m.put("eng.fa", "FA Cup");
        m.put("eng.league_cup", "EFL Cup");
        // España
        m.put("esp.1", "LaLiga");
        m.put("esp.copa_del_rey", "Copa del Rey");
        m.put("esp.super_cup", "Supercopa de España");
        // Italia
        m.put("ita.1", "Serie A");
        m.put("ita.coppa_italia", "Coppa Italia");
        m.put("ita.super_cup", "Supercoppa Italiana");
        // Alemania
        m.put("ger.1", "Bundesliga");
        m.put("ger.dfb_pokal", "DFB-Pokal");
        m.put("ger.super_cup", "DFL-Supercup");
        // Francia
        m.put("fra.1", "Ligue 1");
        m.put("fra.coupe_de_france", "Coupe de France");
        m.put("fra.super_cup", "Trophée des Champions");
        // Europa
        m.put("uefa.champions", "Champions League");
        m.put("uefa.europa", "Europa League");
        m.put("uefa.europa.conf", "Conference League");
        m.put("uefa.super_cup", "Supercopa de Europa");
        // Américas
        m.put("usa.1", "MLS");
        m.put("concacaf.leagues.cup", "Leagues Cup");
        m.put("conmebol.libertadores", "Copa Libertadores");
        m.put("conmebol.sudamericana", "Copa Sudamericana");
        m.put("conmebol.recopa", "Recopa Sudamericana");
        m.put("ecu.1", "LigaPro Ecuador");
        m.put("arg.1", "Liga Profesional");
        m.put("arg.copa", "Copa Argentina");
        m.put("arg.copa_de_la_superliga", "Copa de la Liga");
        m.put("arg.supercopa", "Supercopa Argentina");
        m.put("arg.trofeo_de_la_campeones", "Trofeo de Campeones");
        // Selecciones / FIFA
        m.put("fifa.world", "Mundial");
        m.put("conmebol.america", "Copa América");
        m.put("uefa.euro", "Eurocopa");
        m.put("uefa.euroq", "Clasificación Eurocopa");
        m.put("uefa.nations", "Nations League");
        m.put("concacaf.nations.league", "Nations League CONCACAF");
        m.put("concacaf.gold", "Gold Cup");
        m.put("concacaf.gold_qual", "Clasificación Gold Cup");
        m.put("fifa.friendly", "Amistoso Internacional");
        m.put("global.finalissima", "Finalissima");
        return Collections.unmodifiableMap(m);
    }

    /** Nombre limpio de la competición: mapa por slug y, si falta, ESPN. */
    private static String espnLeagueName(String slug, JSONObject competition, JSONObject event) {
        String mapped = LEAGUE_NAMES.get(normalizeSlug(slug));
        if (mapped != null) return mapped;
        String key = normalizeSlug(slug);
        if (key.startsWith("fifa.worldq.")) return "Eliminatorias Mundial";
        return espnLeague(competition, event);
    }

    /**
     * Nombre legible de la competición cuando ESPN no da un slug conocido:
     * viene como {@code altGameNote} ("Copa del Rey, Second Round") o, si
     * falta, en el slug de temporada ("2026-27-english-premier-league").
     *
     * <p>Ojo: en las rondas aisladas el slug de temporada es <em>solo</em> la
     * ronda ("second-round", "playoff-phase---second-round"), así que un slug
     * genérico se descarta y manda el {@code altGameNote} sin su sufijo de
     * ronda ("Copa del Rey").</p>
     */
    private static String espnLeague(JSONObject competition, JSONObject event) {
        JSONObject season = event.optJSONObject("season");
        String slug = season == null ? "" : season.optString("slug", "").trim();
        String alt = competition.optString("altGameNote", "").trim();

        String fromSlug = prettyLeague(slug);
        String fromAlt = alt.isEmpty() ? "" : stripRound(alt);
        String best;
        if (GENERIC_ROUND.matcher(fromSlug).find() || fromSlug.isEmpty()) {
            best = fromAlt.isEmpty() ? fromSlug : fromAlt;
        } else {
            best = fromSlug;
        }
        return translateLeague(best.isEmpty() ? "Fútbol" : best);
    }

    /** Slug/alt que solo describen la ronda y no la competición. */
    private static final Pattern GENERIC_ROUND = Pattern.compile(
            "(?i)\\b(round|phase|group|preliminar|qualif|playoff|play-offs?|leg)\\b");

    /** "2026-27-english-premier-league" -> "English Premier League". */
    private static String prettyLeague(String slug) {
        if (slug == null) return "";
        String s = slug.trim().replaceFirst("^\\d{4}(-\\d{2})?-", "");
        if (s.isEmpty()) return "";
        String[] parts = s.split("-");
        StringBuilder sb = new StringBuilder();
        for (String part : parts) {
            if (part.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(Character.toUpperCase(part.charAt(0)));
            if (part.length() > 1) sb.append(part.substring(1));
        }
        return sb.toString();
    }

    /** Quita la ronda tras la coma: "Copa del Rey, Second Round" -> "Copa del Rey". */
    private static String stripRound(String value) {
        String s = value.trim();
        int comma = s.indexOf(',');
        if (comma > 0) s = s.substring(0, comma).trim();
        return s;
    }

    /** Traduce al español las competiciones que más se ven por aquí. */
    private static String translateLeague(String name) {
        String key = name.toLowerCase(Locale.US);
        // El marcador de plantel se conserva: si se pierde, un Mundial
        // femenino o sub-17 pasaría el filtro del catálogo.
        String suffix = "";
        if (key.contains("women") || key.contains("femenin")) suffix = " Femenino";
        if (key.contains("wwcq") || key.contains("women's world cup qualifiers")) {
            return "Eliminatorias Mundial" + suffix;
        }
        if (key.contains("english premier")) return "Premier League";
        if (key.contains("spanish laliga") || key.contains("la liga")) return "LaLiga";
        if (key.contains("uefa champions")) return "Champions League";
        if (key.contains("uefa europa")) return "Europa League";
        if (key.contains("copa del rey")) return "Copa del Rey";
        if (key.contains("italian serie a") || key.contains("serie a")) return "Serie A";
        if (key.contains("german bundesliga") || key.contains("bundesliga")) return "Bundesliga";
        if (key.contains("french ligue 1") || key.contains("ligue 1")) return "Ligue 1";
        if (key.contains("copa libertadores")) return "Copa Libertadores";
        if (key.contains("copa sudamericana")) return "Copa Sudamericana";
        if (key.contains("brazil") && key.contains("serie")) return "Brasileirão";
        if (key.contains("ligamx") || key.contains("mexican liga")) return "Liga MX";
        if (key.contains("colombian")) return "Liga BetPlay";
        if (key.contains("ecuador") || key.contains("ligapro")) return "LigaPro Ecuador";
        if (key.contains("argentine") || key.contains("argentina")) return "Liga Profesional";
        if (key.contains("chilean") || key.contains("chile")) return "Liga Chile";
        if (key.contains("peruvian") || key.contains("peru")) return "Liga 1 Perú";
        if (key.contains("world-cup-qualifiers") || key.contains("world cup qualifiers")
                || key.contains("eliminatorias") || key.contains("clasificatorias")) {
            return "Eliminatorias Mundial" + suffix;
        }
        if (key.contains("world cup") || key.contains("copa del mundo")
                || key.contains("mundial")) {
            return "Mundial" + suffix;
        }
        if (key.contains("fifa")) return "FIFA";
        return name;
    }

    /**
     * Agenda completa de ESPN para AYER, HOY y MAÑANA (zona Ecuador): el
     * calendario que rellena las pestañas aunque el JSON del diario falle.
     * Los partidos llegan sin streams (no hay proveedor para todos), pero
     * garantizan que la app nunca muestre "Sin conexión" con internet.
     */
    /**
     * Scoreboard de ESPN de ayer/hoy/mañana, descargado UNA vez por refresco y
     * compartido entre la agenda (calendario) y la verificación de estado.
     *
     * <p>Es {@code final} y se llena dentro de un carril del pool; el hilo
     * principal solo lee {@link #games()} después de que el future termine, así
     * que la sincronización explícita sobra pero se deja por claridad.</p>
     */
    private static final class EspnWindow {
        private final List<EspnGame> games = new ArrayList<>();

        List<Match> load(long nowMs) {
            final long now = nowMs > 0 ? nowMs : System.currentTimeMillis();
            final long day = 24L * 60L * 60L * 1000L;
            final long[] instants = {now - day, now, now + day};
            List<EspnGame> fetched = new ArrayList<>();
            ExecutorService pool = Executors.newFixedThreadPool(instants.length);
            try {
                List<Future<List<EspnGame>>> futures = new ArrayList<>(instants.length);
                for (final long instant : instants) {
                    futures.add(pool.submit(new Callable<List<EspnGame>>() {
                        @Override public List<EspnGame> call() { return fetchEspn(instant); }
                    }));
                }
                for (Future<List<EspnGame>> future : futures) {
                    try {
                        fetched.addAll(future.get(PER_SOURCE_TIMEOUT_MS, TimeUnit.MILLISECONDS));
                    } catch (Exception ignored) {
                        future.cancel(true);
                    }
                }
            } finally {
                pool.shutdownNow();
            }

            games.clear();
            games.addAll(fetched);

            List<Match> matches = new ArrayList<>(games.size());
            for (EspnGame game : games) {
                Match match = new Match();
                match.setId("espn-" + (game.id.isEmpty()
                        ? Integer.toHexString((game.home + game.away + game.league).hashCode())
                        : game.id));
                match.setLiga(game.league);
                match.setLocal(game.home);
                match.setVisitante(game.away);
                match.setKickoffIso(EcuTime.isoUtc(game.startMs));
                match.setHora(EcuTime.horaEcu(game.startMs));
                match.setFinalizado(game.finished);
                matches.add(match);
            }
            Log.i(TAG, "ESPN agenda: " + matches.size() + " partidos del catálogo");
            return matches;
        }

        List<EspnGame> games() {
            return games;
        }
    }

    /** Normaliza un nombre de equipo: sin acentos, sin clubes ni puntuación. */
    private static String normTeam(String name) {
        if (name == null) return "";
        String s = name.trim();
        if (s.isEmpty()) return "";
        s = Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}+", ""); // acentos
        s = s.toLowerCase(Locale.US);
        s = s.replaceAll("[^a-z0-9]+", " ").trim();
        if (s.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (String token : s.split(" ")) {
            if (NON_SIGNIFICANT.contains(token)) continue;
            if (token.length() <= 1) continue;
            String alias = TEAM_ALIASES.get(token);
            String value = alias == null ? token : alias;
            if (value.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(value);
        }
        return sb.length() > 0 ? sb.toString() : s;
    }

    /**
     * Variantes del MISMO equipo entre la agenda en español y el nombre oficial
     * de ESPN. Sin esto "Bayern München" y "Bayern Munich" eran dos partidos
     * distintos: uno con stream y otro "Sin fuentes".
     */
    private static final Map<String, String> TEAM_ALIASES = buildTeamAliases();

    private static Map<String, String> buildTeamAliases() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("munchen", "munich");
        m.put("monchengladbach", "gladbach");
        m.put("milano", "milan");
        m.put("internazionale", "inter");
        m.put("torino", "turin");
        m.put("koln", "cologne");
        m.put("genova", "genoa");
        m.put("lisboa", "lisbon");
        m.put("wien", "vienna");
        m.put("wolves", "wolverhampton");
        m.put("spurs", "tottenham");
        m.put("marseille", "marsella");
        return Collections.unmodifiableMap(m);
    }

    /** Palabras de relleno que aparecen en un nombre sí y en la otra fuente no. */
    private static final List<String> NON_SIGNIFICANT = java.util.Arrays.asList(
            "fc", "cf", "sc", "ca", "cd", "ac", "as", "ss", "us", "fk", "acf", "afc",
            "club", "de", "del", "do", "da", "das", "dos", "the");

    /**
     * 0..1: cuánto se parecen dos nombres de equipo. Sólo devuelve ≥ 0,8 con
     * evidencia fuerte (iguales, uno contenido en el otro, prefijo/sufijo o
     * alta similitud de bigramas), porque un falso positivo aquí fusionaría dos
     * partidos distintos o marcaría como FINALIZADO uno que no lo está.
     */
    private static double teamSim(String a, String b) {
        if (a.isEmpty() || b.isEmpty()) return 0d;
        if (a.equals(b)) return 1d;
        // "Argentina U17" no es "Argentina": el calificador debe coincidir.
        if (!qualifiers(a).equals(qualifiers(b))) return 0d;
        // Tokens "significativos" (≥5 letras): el núcleo del nombre.
        List<String> ta = coreTokens(a);
        List<String> tb = coreTokens(b);
        if (!ta.isEmpty() && !tb.isEmpty()) {
            if (ta.equals(tb)) return 0.95d;
            if (ta.containsAll(tb) || tb.containsAll(ta)) return 0.9d;
            if (prefixMatch(ta, tb)) return 0.85d;
            // Último recurso: "borussia m gladbach" vs "borussia monchengladbach"
            // o "bayern munchen" vs "bayern munchen" escritos distinto.
            if (dice(a, b) >= 0.82d) return 0.8d;
            return 0d;
        }
        // Un nombre es demasiado corto para tener núcleo ("Lyon", "Braga").
        return prefixMatch(tokens(a, 4), tokens(b, 4)) ? 0.8d : 0d;
    }

    /** Igualdad parcial: prefijo/sufijo compartido ("gladbach" ~ "monchengladbach"). */
    private static boolean prefixMatch(List<String> xs, List<String> ys) {
        for (String x : xs) {
            for (String y : ys) {
                if (x.equals(y)) continue; // ya cubierto por igualdad/subconjunto
                if (x.length() >= 4 && y.length() >= 4
                        && (x.startsWith(y) || y.startsWith(x)
                        || x.endsWith(y) || y.endsWith(x))) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Coeficiente de Dice sobre bigramas (0..1) de dos cadenas normalizadas. */
    private static double dice(String a, String b) {
        if (a.length() < 2 || b.length() < 2) return 0d;
        java.util.Map<String, Integer> counts = new LinkedHashMap<>();
        for (int i = 0; i < a.length() - 1; i++) {
            String bigram = a.substring(i, i + 2);
            Integer current = counts.get(bigram);
            counts.put(bigram, current == null ? 1 : current + 1);
        }
        int shared = 0;
        for (int i = 0; i < b.length() - 1; i++) {
            String bigram = b.substring(i, i + 2);
            Integer current = counts.get(bigram);
            if (current != null && current > 0) {
                shared++;
                counts.put(bigram, current - 1);
            }
        }
        return (2.0d * shared) / ((a.length() - 1) + (b.length() - 1));
    }

    private static List<String> tokens(String value, int minLength) {
        List<String> out = new ArrayList<>();
        for (String token : value.split(" ")) {
            if (token.length() >= minLength) out.add(token);
        }
        return out;
    }

    private static List<String> coreTokens(String value) {
        List<String> out = new ArrayList<>();
        for (String token : value.split(" ")) {
            if (token.length() >= 5) out.add(token);
        }
        return out;
    }

    /** Categorías que distinguen planteles: sub-17/20/23, femenino, reservas. */
    private static final Pattern CATEGORIA = Pattern.compile(
            "(u\\d{2}|sub\\d{2}|women|femenino|femenina|femeni|reserves?|juvenil)");

    /** Conjunto ordenado de calificadores de plantel de un nombre normalizado. */
    private static String qualifiers(String value) {
        StringBuilder sb = new StringBuilder();
        Matcher m = CATEGORIA.matcher(value);
        while (m.find()) {
            if (sb.length() > 0) sb.append(',');
            sb.append(m.group(1));
        }
        return sb.toString();
    }
}
