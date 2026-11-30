package tv.miptv.max.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.LruCache;

import java.io.InputStream;
import java.text.Normalizer;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Escudos REALES incluidos en assets/crests/ (pack luukhopman/football-logos).
 * Cero red: inmune al DNS filter y funciona offline.
 *
 * <p><b>RAM (bug corregido):</b> el {@link LruCache} tenía {@code maxSize = 32}
 * mientras {@code sizeOf()} devolvía {@link Bitmap#getByteCount()} (miles de
 * bytes). Resultado: un solo escudo llenaba la caché y el resto se descartaba en
 * cada bind, decodificando PNGs a cada scroll. Ahora el presupuesto es de
 * {@code 4 * 1024 * 1024} bytes reales. Cada escudo se decodifica en
 * {@link Bitmap.Config#ARGB_8888} (obligatorio: con {@code RGB_565} se pierde el
 * canal alpha y los escudos transparentes salían como cajas negras) y se
 * reescala a un máximo de 96x96 px (~36 KB por escudo).
 *
 * <p>El pack cubre las 5 grandes ligas europeas, Sudamérica (Brasil, Argentina,
 * Ecuador, Colombia, Chile, Perú, Uruguay, Paraguay, Bolivia, Venezuela) y la
 * Liga MX; los escudos sudamericanos se normalizaron a <=96x96 px.
 *
 * <p>Si un equipo no tiene escudo en el pack, el adapter usa el emblema
 * procedural de {@link CrestDrawable}.
 */
public final class CrestCache {

    /** Tamaño máximo del bitmap en px (los ImageView de la UI miden 44-56 dp). */
    private static final int MAX_PX = 96;

    /** Presupuesto real de RAM para escudos: 4 MB. */
    private static final int MAX_BYTES = 4 * 1024 * 1024;

    /** Directorio del pack dentro de assets/. */
    private static final String DIR = "crests/";

    /**
     * Alias: nombre que usan las agendas -> fichero real del pack.
     * Los feeds mezclan español/inglés ("Bayern Múnich", "Manchester City FC",
     * "Barcelona SC"), así que se normaliza antes de comparar.
     */
    private static final Map<String, String> ALIASES = new HashMap<String, String>();

    static {
        // ---- España ----
        alias("real madrid", "real-madrid");
        alias("real madrid cf", "real-madrid");
        alias("fc barcelona", "barcelona");
        alias("barca", "barcelona");
        alias("barça", "barcelona");
        alias("barcelona", "barcelona");
        alias("atletico de madrid", "atletico-madrid");
        alias("atletico madrid", "atletico-madrid");
        alias("atletico", "atletico-madrid");
        alias("club atletico de madrid", "atletico-madrid");
        alias("sevilla fc", "sevilla");
        alias("real betis", "real-betis-balompie");
        alias("betis", "real-betis-balompie");
        alias("real sociedad", "real-sociedad");
        alias("athletic bilbao", "athletic-bilbao");
        alias("athletic club", "athletic-bilbao");
        alias("valencia cf", "valencia");
        alias("villarreal cf", "villarreal");
        alias("celta de vigo", "celta-vigo");
        alias("celta vigo", "celta-vigo");
        // QA: los feeds escriben "Celta de Vigo II" / "2 Celta de Vigo II" / "Celta Fortuna".
        alias("celta de vigo ii", "celta-vigo");
        alias("2 celta de vigo ii", "celta-vigo");
        alias("celta vigo ii", "celta-vigo");
        alias("celta fortuna", "celta-vigo");
        alias("espanyol de barcelona", "espanyol-barcelona");
        alias("deportivo alaves", "deportivo-alaves");
        alias("alaves", "deportivo-alaves");

        // ---- Inglaterra ----
        alias("manchester city", "manchester-city");
        alias("manchester city fc", "manchester-city");
        alias("man city", "manchester-city");
        alias("manchester united", "manchester-united");
        alias("manchester united fc", "manchester-united");
        alias("man united", "manchester-united");
        alias("man utd", "manchester-united");
        alias("liverpool fc", "liverpool");
        alias("chelsea fc", "chelsea");
        alias("arsenal fc", "arsenal");
        alias("tottenham hotspur", "tottenham-hotspur");
        alias("tottenham", "tottenham-hotspur");
        alias("newcastle united", "newcastle-united");
        alias("newcastle", "newcastle-united");
        alias("nottingham forest", "nottingham-forest");
        alias("aston villa", "aston-villa");
        alias("brighton", "brighton-hove-albion");
        alias("brighton hove albion", "brighton-hove-albion");
        alias("crystal palace", "crystal-palace");
        alias("west ham", "west-ham");
        alias("leeds", "leeds-united");
        alias("hull", "hull-city");
        alias("coventry", "coventry-city");

        // ---- Italia ----
        alias("inter", "inter-milan");
        alias("inter milan", "inter-milan");
        alias("inter de milan", "inter-milan");
        alias("internazionale", "inter-milan");
        alias("fc internazionale", "inter-milan");
        alias("ac milan", "milan");
        alias("milan", "milan");
        alias("juventus", "juventus");
        alias("juve", "juventus");
        alias("ssc napoli", "napoli");
        alias("as roma", "roma");
        alias("ss lazio", "lazio");
        alias("atalanta", "atalanta-bc");
        alias("fiorentina", "acf-fiorentina");
        alias("bologna", "bologna-1909");
        alias("como", "como-1907");
        alias("parma", "parma-calcio-1913");
        alias("cagliari", "cagliari-calcio");
        alias("frosinone", "frosinone-calcio");

        // ---- Alemania ----
        alias("bayern munchen", "bayern-munich");
        alias("bayern munich", "bayern-munich");
        alias("bayern de munich", "bayern-munich");
        alias("fc bayern", "bayern-munich");
        alias("bayern", "bayern-munich");
        alias("borussia dortmund", "borussia-dortmund");
        alias("dortmund", "borussia-dortmund");
        alias("bvb", "borussia-dortmund");
        alias("rb leipzig", "leipzig");
        alias("rasenballsport leipzig", "leipzig");
        alias("bayer leverkusen", "bayer-04-leverkusen");
        alias("leverkusen", "bayer-04-leverkusen");
        alias("eintracht frankfurt", "eintracht-frankfurt");
        alias("frankfurt", "eintracht-frankfurt");
        alias("monchengladbach", "borussia-monchengladbach");
        alias("gladbach", "borussia-monchengladbach");
        alias("koln", "1-koln");
        alias("mainz", "1-mainz-05");
        alias("union berlin", "1-union-berlin");
        alias("hoffenheim", "1899-hoffenheim");
        alias("hamburgo", "hamburger");

        // ---- Francia ----
        alias("psg", "paris-saint-germain");
        alias("paris saint germain", "paris-saint-germain");
        alias("paris sg", "paris-saint-germain");
        alias("olympique marseille", "olympique-marseille");
        alias("olympique de marseille", "olympique-marseille");
        alias("om", "olympique-marseille");
        alias("marseille", "olympique-marseille");
        alias("olympique lyon", "olympique-lyon");
        alias("olympique lyonnais", "olympique-lyon");
        alias("lyon", "olympique-lyon");
        alias("as monaco", "monaco");
        alias("lille", "losc-lille");
        alias("losc", "losc-lille");
        alias("rennes", "stade-rennais");
        alias("brest", "stade-brestois-29");

        // ---- Portugal ----
        alias("porto", "porto");
        alias("oporto", "porto");
        alias("fc porto", "porto");
        alias("sporting cp", "sporting-cp");
        alias("sporting de lisboa", "sporting-cp");
        alias("sporting lisboa", "sporting-cp");
        alias("benfica", "sl-benfica");
        alias("sl benfica", "sl-benfica");

        // ---- Brasil (Brasileirão) ----
        alias("flamengo", "flamengo");
        alias("cr flamengo", "flamengo");
        alias("clube de regatas do flamengo", "flamengo");
        alias("palmeiras", "palmeiras");
        alias("se palmeiras", "palmeiras");
        alias("sociedade esportiva palmeiras", "palmeiras");
        alias("corinthians", "corinthians");
        alias("sc corinthians", "corinthians");
        alias("corinthians paulista", "corinthians");
        alias("gremio", "gremio");
        alias("gremio fbpa", "gremio");
        alias("internacional", "internacional");
        alias("sc internacional", "internacional");
        alias("inter de porto alegre", "internacional");
        alias("inter porto alegre", "internacional");
        alias("rb bragantino", "rb-bragantino");
        alias("red bull bragantino", "rb-bragantino");
        alias("bragantino", "rb-bragantino");
        alias("atletico mineiro", "atletico-mineiro");
        alias("atletico mg", "atletico-mineiro");
        alias("atletico-mg", "atletico-mineiro");
        alias("vasco da gama", "vasco-da-gama");
        alias("vasco", "vasco-da-gama");
        alias("cr vasco da gama", "vasco-da-gama");
        alias("sao paulo", "sao-paulo");
        alias("sao paulo fc", "sao-paulo");
        alias("santos", "santos");
        alias("santos fc", "santos");
        alias("fluminense", "fluminense");
        alias("fluminense fc", "fluminense");
        alias("botafogo", "botafogo");
        alias("botafogo fr", "botafogo");
        alias("cruzeiro", "cruzeiro");
        alias("bahia", "bahia");
        alias("ec bahia", "bahia");
        alias("athletico paranaense", "athletico-paranaense");
        alias("athletico-pr", "athletico-paranaense");
        alias("coritiba", "coritiba");
        alias("vitoria", "vitoria");
        alias("ec vitoria", "vitoria");
        alias("mirassol", "mirassol");
        alias("chapecoense", "chapecoense");
        alias("remo", "remo");

        // ---- Argentina (Liga Profesional) ----
        alias("boca juniors", "boca-juniors");
        alias("ca boca juniors", "boca-juniors");
        alias("boca", "boca-juniors");
        alias("river plate", "river-plate");
        alias("ca river plate", "river-plate");
        alias("river", "river-plate");
        alias("racing", "racing-club");
        alias("racing club", "racing-club");
        alias("racing de avellaneda", "racing-club");
        alias("independiente", "independiente");
        alias("ca independiente", "independiente");
        alias("san lorenzo", "san-lorenzo");
        alias("velez", "velez-sarsfield");
        alias("velez sarsfield", "velez-sarsfield");
        alias("estudiantes", "estudiantes-la-plata");
        alias("estudiantes de la plata", "estudiantes-la-plata");
        alias("estudiantes la plata", "estudiantes-la-plata");
        alias("talleres", "talleres");
        alias("talleres de cordoba", "talleres");
        alias("rosario central", "rosario-central");
        alias("newells old boys", "newells-old-boys");
        alias("newell s old boys", "newells-old-boys");
        alias("huracan", "huracan");
        alias("lanus", "lanus");
        alias("defensa y justicia", "defensa-y-justicia");
        alias("argentinos juniors", "argentinos-juniors");
        alias("gimnasia", "gimnasia-la-plata");
        alias("gimnasia la plata", "gimnasia-la-plata");
        alias("banfield", "banfield");
        alias("tigre", "tigre");
        alias("belgrano", "belgrano");
        alias("central cordoba", "central-cordoba");
        alias("atletico tucuman", "atletico-tucuman");
        alias("union santa fe", "union-santa-fe");
        alias("platense", "platense");
        alias("instituto", "instituto");
        alias("barracas central", "barracas-central");
        alias("independiente rivadavia", "independiente-rivadavia");

        // ---- Ecuador (LigaPro) ----
        alias("independiente del valle", "independiente-del-valle");
        alias("independiente dv", "independiente-del-valle");
        alias("idv", "independiente-del-valle");
        alias("ldu quito", "ldu-quito");
        alias("ldu", "ldu-quito");
        alias("liga de quito", "ldu-quito");
        alias("ldu de quito", "ldu-quito");
        alias("barcelona sc", "barcelona-sc");
        alias("barcelona sporting club", "barcelona-sc");
        alias("barcelona de guayaquil", "barcelona-sc");
        alias("emelec", "emelec");
        alias("club sport emelec", "emelec");
        alias("el nacional", "el-nacional");
        alias("cd el nacional", "el-nacional");
        alias("aucas", "aucas");
        alias("deportivo cuenca", "deportivo-cuenca");
        alias("universidad catolica quito", "universidad-catolica-quito");
        alias("universidad catolica del ecuador", "universidad-catolica-quito");
        alias("universidad catolica ecuador", "universidad-catolica-quito");
        alias("orense", "orense");
        alias("delfin", "delfin");
        alias("tecnico universitario", "tecnico-universitario");
        alias("macara", "macara");
        alias("mushuc runa", "mushuc-runa");
        alias("manta", "manta-fc");
        alias("manta fc", "manta-fc");
        alias("guayaquil city", "guayaquil-city");
        alias("libertad ecuador", "libertad-ecuador");

        // ---- Colombia (Liga BetPlay) ----
        alias("atletico nacional", "atletico-nacional");
        alias("atletico nacional medellin", "atletico-nacional");
        alias("nacional de medellin", "atletico-nacional");
        alias("millonarios", "millonarios");
        alias("millonarios fc", "millonarios");
        alias("independiente medellin", "independiente-medellin");
        alias("independiente medellin dim", "independiente-medellin");
        alias("dim", "independiente-medellin");
        alias("once caldas", "once-caldas");
        alias("america de cali", "america-de-cali");
        alias("america cali", "america-de-cali");
        alias("deportivo cali", "deportivo-cali");
        alias("atletico junior", "atletico-junior");
        alias("junior", "atletico-junior");
        alias("junior de barranquilla", "atletico-junior");
        alias("santa fe", "santa-fe");
        alias("independiente santa fe", "santa-fe");
        alias("deportes tolima", "deportes-tolima");
        alias("aguilas doradas", "aguilas-doradas");
        alias("atletico bucaramanga", "atletico-bucaramanga");
        alias("bucaramanga", "atletico-bucaramanga");
        alias("alianza fc", "alianza-fc");
        alias("alianza petrolera", "alianza-fc");
        alias("deportivo pasto", "deportivo-pasto");
        alias("deportivo pereira", "deportivo-pereira");
        alias("fortaleza ceif", "fortaleza-ceif");
        alias("jaguares de cordoba", "jaguares-cordoba");
        alias("llaneros fc", "llaneros-fc");
        alias("internacional de bogota", "internacional-bogota");
        alias("cucuta deportivo", "cucuta-deportivo");
        alias("boyaca chico", "boyaca-chico");

        // ---- Chile (Primera División) ----
        alias("colo colo", "colo-colo");
        alias("colo-colo", "colo-colo");
        alias("universidad de chile", "universidad-de-chile");
        alias("u de chile", "universidad-de-chile");
        // QA: la agenda escribe "Universidad Chile" (sin "de").
        alias("universidad chile", "universidad-de-chile");
        alias("universidad catolica", "universidad-catolica-chile");
        alias("universidad catolica de chile", "universidad-catolica-chile");
        alias("audax italiano", "audax-italiano");
        alias("huachipato", "huachipato");
        alias("cobresal", "cobresal");
        alias("palestino", "palestino");
        alias("union la calera", "union-la-calera");
        alias("ohiggins", "ohiggins");
        alias("o higgins", "ohiggins");
        alias("coquimbo unido", "coquimbo-unido");
        alias("la serena", "la-serena");
        alias("deportes la serena", "la-serena");
        alias("nublense", "nublense");
        alias("deportes concepcion", "deportes-concepcion");
        alias("deportes limache", "deportes-limache");
        alias("everton de vina del mar", "everton-chile");
        alias("everton chile", "everton-chile");
        alias("everton cd", "everton-chile");
        alias("universidad de concepcion", "universidad-de-concepcion");
        // QA: "Univ. Concepción" normaliza a "univ concepcion".
        alias("univ concepcion", "universidad-de-concepcion");
        alias("universidad concepcion", "universidad-de-concepcion");

        // ---- Perú (Liga 1) ----
        alias("universitario", "universitario");
        alias("universitario de deportes", "universitario");
        alias("alianza lima", "alianza-lima");
        alias("sporting cristal", "sporting-cristal");
        alias("cienciano", "cienciano");
        alias("cienciano del cusco", "cienciano");
        alias("melgar", "melgar");
        alias("fbc melgar", "melgar");
        alias("sport huancayo", "sport-huancayo");
        alias("cusco fc", "cusco-fc");
        alias("utc", "utc-cajamarca");
        alias("utc cajamarca", "utc-cajamarca");
        alias("sport boys", "sport-boys");
        alias("alianza atletico", "alianza-atletico");
        alias("atletico grau", "atletico-grau");
        alias("adt", "adt-tarma");
        alias("comerciantes unidos", "comerciantes-unidos");
        alias("deportivo garcilaso", "deportivo-garcilaso");
        alias("los chankas", "los-chankas");

        // ---- Uruguay ----
        alias("nacional", "nacional");
        alias("club nacional de football", "nacional");
        alias("cd nacional", "nacional-madeira");
        alias("nacional madeira", "nacional-madeira");
        alias("penarol", "penarol");
        alias("club atletico penarol", "penarol");
        alias("danubio", "danubio");
        alias("defensor sporting", "defensor-sporting");
        alias("liverpool montevideo", "liverpool-montevideo");
        alias("liverpool fc montevideo", "liverpool-montevideo");
        alias("cerro largo", "cerro-largo");
        alias("montevideo wanderers", "montevideo-wanderers");
        alias("wanderers", "montevideo-wanderers");
        alias("boston river", "boston-river");
        alias("progreso", "progreso");
        alias("cerro", "cerro");
        alias("albion", "albion-fc");
        alias("montevideo city torque", "montevideo-city-torque");
        alias("racing montevideo", "racing-montevideo");
        alias("juventud", "juventud");
        alias("deportivo maldonado", "deportivo-maldonado");

        // ---- Paraguay ----
        alias("cerro porteno", "cerro-porteno");
        alias("olimpia", "olimpia");
        alias("club olimpia", "olimpia");
        alias("guarani", "guarani");
        alias("club guarani", "guarani");
        alias("libertad", "libertad");
        alias("libertad asuncion", "libertad");
        alias("nacional asuncion", "nacional-asuncion");
        alias("sportivo luqueno", "sportivo-luqueno");
        alias("sportivo trinidense", "sportivo-trinidense");
        alias("sportivo ameliano", "sportivo-ameliano");
        alias("sportivo san lorenzo", "sportivo-san-lorenzo");
        alias("deportivo recoleta", "deportivo-recoleta");
        alias("rubio nu", "rubio-nu");
        alias("2 de mayo", "2-de-mayo");

        // ---- Bolivia ----
        alias("bolivar", "bolivar");
        alias("club bolivar", "bolivar");
        alias("the strongest", "the-strongest");
        alias("strongest", "the-strongest");
        alias("always ready", "always-ready");
        alias("blooming", "blooming");
        alias("aurora", "aurora");
        alias("oriente petrolero", "oriente-petrolero");
        alias("nacional potosi", "nacional-potosi");
        alias("guabira", "guabira");
        alias("independiente petrolero", "independiente-petrolero");
        alias("gv san jose", "gv-san-jose");
        alias("abb", "abb");

        // ---- Venezuela ----
        alias("deportivo tachira", "deportivo-tachira");
        alias("caracas fc", "caracas-fc");
        alias("caracas", "caracas-fc");

        // ---- Liga MX ----
        alias("america", "america");
        alias("club america", "america");
        alias("chivas", "chivas");
        alias("guadalajara", "chivas");
        alias("cd guadalajara", "chivas");
        alias("chivas guadalajara", "chivas");
        alias("cruz azul", "cruz-azul");
        alias("tigres", "tigres");
        alias("tigres uanl", "tigres");
        alias("monterrey", "monterrey");
        alias("rayados", "monterrey");
        alias("rayados de monterrey", "monterrey");
        alias("pumas", "pumas-unam");
        alias("pumas unam", "pumas-unam");
        alias("toluca", "toluca");
        alias("deportivo toluca", "toluca");
        alias("leon", "leon");
        alias("club leon", "leon");
        alias("santos laguna", "santos-laguna");
        alias("pachuca", "pachuca");
        alias("atlas", "atlas");
        alias("necaxa", "necaxa");
        alias("tijuana", "tijuana");
        alias("xolos", "tijuana");
        alias("club tijuana", "tijuana");
        alias("queretaro", "queretaro");
        alias("puebla", "puebla");
        alias("atletico san luis", "atletico-san-luis");
        alias("san luis", "atletico-san-luis");
        alias("juarez", "juarez");
        alias("fc juarez", "juarez");
        alias("mazatlan", "mazatlan");
        alias("mazatlan fc", "mazatlan");
        alias("atlante", "atlante");

        // ---- Otros habituales en las agendas ----
        alias("galatasaray", "galatasaray");
        alias("fenerbahce", "fenerbahce");
        alias("besiktas", "besiktas");
        alias("ajax", "ajax-amsterdam");
        alias("ajax amsterdam", "ajax-amsterdam");
        alias("psv", "psv-eindhoven");
        alias("psv eindhoven", "psv-eindhoven");
        alias("feyenoord", "feyenoord-rotterdam");
        alias("az alkmaar", "az-alkmaar");
        alias("sporting braga", "braga");
    }

    private static void alias(String from, String to) {
        ALIASES.put(from, to);
    }

    private final Context ctx;
    private final LruCache<String, Bitmap> cache;

    /** Nombres de fichero del pack (sin .png), cargados una sola vez. */
    private Set<String> assetNames;

    public CrestCache(Context appCtx) {
        ctx = appCtx.getApplicationContext();
        cache = new LruCache<String, Bitmap>(MAX_BYTES) {
            @Override
            protected int sizeOf(String key, Bitmap b) {
                return b == null ? 0 : b.getByteCount();
            }
        };
    }

    /** Escudo ya escalado (<= {@value #MAX_PX} px) o {@code null} si no está en el pack. */
    public Bitmap get(String teamName) {
        if (teamName == null) return null;
        String slug = slug(teamName);
        if (slug.isEmpty()) return null;

        Bitmap bmp = cache.get(slug);
        if (bmp != null) return bmp;

        String asset = resolveAsset(slug);
        if (!assets().contains(asset)) return null;

        InputStream is = null;
        try {
            // Pasada 1: solo dimensiones (no reserva memoria del bitmap).
            is = ctx.getAssets().open(DIR + asset + ".png");
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeStream(is, null, bounds);
            is.close();
            is = null;

            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;

            int sample = 1;
            int largest = Math.max(bounds.outWidth, bounds.outHeight);
            while (largest / (sample * 2) >= MAX_PX) {
                sample *= 2;
            }

            // Pasada 2: decodificación real, ARGB_8888 para conservar transparencia.
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            opts.inSampleSize = sample;
            opts.inScaled = false;

            is = ctx.getAssets().open(DIR + asset + ".png");
            Bitmap decoded = BitmapFactory.decodeStream(is, null, opts);
            if (decoded == null) return null;

            Bitmap scaled = decoded;
            int w = decoded.getWidth();
            int h = decoded.getHeight();
            if (w > MAX_PX || h > MAX_PX) {
                float ratio = Math.min((float) MAX_PX / w, (float) MAX_PX / h);
                int tw = Math.max(1, Math.round(w * ratio));
                int th = Math.max(1, Math.round(h * ratio));
                scaled = Bitmap.createScaledBitmap(decoded, tw, th, true);
                if (scaled != decoded) {
                    decoded.recycle();
                }
            }

            cache.put(slug, scaled);
            return scaled;
        } catch (Exception e) {
            return null; // sin escudo real -> emblema procedural
        } catch (OutOfMemoryError oom) {
            return null; // 1.5 GB de RAM: nunca tumbar la app por un escudo
        } finally {
            if (is != null) {
                try {
                    is.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    /** Vacía la caché (p. ej. al recibir onLowMemory). */
    public void clear() {
        cache.evictAll();
    }

    /**
     * Nombre de equipo -> slug del pack de escudos (sin extensión).
     * Público para reutilizar la misma regla en tests y en el exportador M3U.
     */
    public static String slug(String s) {
        if (s == null) return "";
        String n = normalize(s);
        if (n.isEmpty()) return "";

        String direct = ALIASES.get(n);
        if (direct != null) return direct;

        // "Atlético de Madrid" -> "atletico madrid"
        String stripped = n.replaceAll(
                "\\b(fc|afc|cf|rcd|sc|ac|as|ss|ssc|ca|club|cd|ud|de|the)\\b", " ").trim();
        stripped = stripped.replaceAll("\\s+", " ").trim();

        String alias = ALIASES.get(stripped);
        if (alias != null) return alias;

        String slug = stripped.replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        if (slug.isEmpty()) {
            slug = n.replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        }
        alias = ALIASES.get(slug);
        return alias != null ? alias : slug;
    }

    /**
     * Resuelve el slug contra los ficheros reales del pack. El pack usa nombres
     * largos ("brighton-hove-albion", "sl-benfica", "olympique-marseille"), así
     * que si el slug exacto no existe probamos prefijo/sufijo único.
     */
    private String resolveAsset(String slug) {
        Set<String> names = assets();
        if (names.isEmpty() || names.contains(slug)) return slug;

        String byPrefix = null;
        int prefixCount = 0;
        String bySuffix = null;
        int suffixCount = 0;
        for (String name : names) {
            if (name.startsWith(slug + "-")) {
                byPrefix = name;
                prefixCount++;
            } else if (name.endsWith("-" + slug)) {
                bySuffix = name;
                suffixCount++;
            }
        }
        if (prefixCount == 1) return byPrefix;
        if (suffixCount == 1) return bySuffix;
        return slug;
    }

    private synchronized Set<String> assets() {
        if (assetNames != null) return assetNames;
        Set<String> names = new HashSet<String>();
        try {
            String[] list = ctx.getAssets().list("crests");
            if (list != null) {
                for (String file : list) {
                    if (file != null && file.toLowerCase(Locale.US).endsWith(".png")) {
                        names.add(file.substring(0, file.length() - 4));
                    }
                }
            }
        } catch (Exception ignored) {
            // Sin assets: todo cae al emblema procedural.
        }
        assetNames = names;
        return names;
    }

    /** minúsculas, sin acentos, sin puntuación, espacios colapsados. */
    private static String normalize(String s) {
        String n = Normalizer.normalize(s, Normalizer.Form.NFD)
                .replaceAll("\\p{InCombiningDiacriticalMarks}+", "")
                .toLowerCase(Locale.ROOT);
        n = n.replace('&', ' ');
        n = n.replaceAll("[^a-z0-9]+", " ");
        return n.replaceAll("\\s+", " ").trim();
    }
}
