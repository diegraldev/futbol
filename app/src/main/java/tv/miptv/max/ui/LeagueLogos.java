package tv.miptv.max.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;
import android.util.LruCache;

import java.text.Normalizer;
import java.util.Locale;

import tv.miptv.max.R;

/**
 * Emblemas REALES de competición, incluidos en {@code res/drawable-nodpi/}
 * (pack ESPN, PNG con transparencia). Cero red: inmune al filtro DNS y funciona
 * sin conexión, igual que {@link CrestCache}.
 *
 * <p>El mapeo va por palabras clave porque la agenda mezcla nombres
 * ("LaLiga SmartBank", "Brasileirão", "LigaPro Serie A", "Primera A"…). El orden
 * de las comprobaciones importa: {@code "Championship"} contiene
 * {@code "champions"} y {@code "LigaPro Serie A"} contiene {@code "serie a"}.</p>
 */
public final class LeagueLogos {

    /** Bitmaps ya escalados al tamaño de un chip (20 dp). */
    private static final LruCache<String, Bitmap> CACHE = new LruCache<String, Bitmap>(24);

    private LeagueLogos() {
    }

    /**
     * Competición -> recurso PNG real. Devuelve el emblema genérico
     * ({@link R.drawable#ic_league_otros}) si no hay logo para esa liga.
     */
    public static int res(String liga) {
        String l = normalize(liga);
        if (l.isEmpty()) {
            return R.drawable.ic_league_otros;
        }

        // --- Copa continental ---
        if (l.contains("libertadores")) return R.drawable.league_libertadores;
        if (l.contains("sudamericana")) return R.drawable.league_sudamericana;

        // --- Copas europeas ---
        // "Championship" (2ª inglesa) NO es la Champions League.
        if (l.contains("championship")) return R.drawable.league_championship;
        if (l.contains("champions") || l.contains("uefa")) return R.drawable.league_champions;

        // --- Sudamérica (antes que "serie a": LigaPro Serie A es Ecuador) ---
        if (l.contains("brasileir") || l.contains("brasil")) return R.drawable.league_brasileirao;
        if (l.contains("ligapro") || l.contains("ecuador")) return R.drawable.league_ecuador;
        if (l.contains("betplay") || l.contains("colombia") || l.contains("primera a")) {
            return R.drawable.league_colombia;
        }
        if (l.contains("liga 1") || l.contains("peru")) return R.drawable.league_peru;
        if (l.contains("liga mx") || l.contains("mexico")) return R.drawable.league_ligamx;
        if (l.contains("liga profesional") || l.contains("argentina")) return R.drawable.league_argentina;
        if (l.contains("mls")) return R.drawable.league_mls;

        // --- España (la 2 antes que LaLiga) ---
        if (l.contains("laliga 2") || l.contains("la liga 2")
                || l.contains("smartbank") || l.contains("segunda division")) {
            return R.drawable.league_laliga2;
        }
        if (l.contains("laliga") || l.contains("la liga")) return R.drawable.league_laliga;

        // --- Top 5 europeas ---
        if (l.contains("premier") || l.contains("epl")) return R.drawable.league_premier;
        if (l.contains("ligue 1") || l.contains("ligue1")) return R.drawable.league_ligue1;
        if (l.contains("bundesliga")) return R.drawable.league_bundesliga;
        if (l.contains("serie a") || l.contains("serie-a")) return R.drawable.league_seriea;

        // --- Otras europeas ---
        if (l.contains("primeira liga") || l.contains("portugal")) return R.drawable.league_portugal;
        if (l.contains("eredivisie")) return R.drawable.league_eredivisie;
        if (l.contains("super lig") || l.contains("superlig")) return R.drawable.league_superlig;

        // --- Chile ---
        if (l.contains("primera division") || l.contains("chile")) return R.drawable.league_chile;

        return R.drawable.ic_league_otros;
    }

    /**
     * Drawable del logo ya escalado a {@code dp} (los {@code drawableStart} de un
     * TextView usan el tamaño intrínseco, así que el bitmap debe medir los px
     * exactos: 20 dp en un Fire TV xhdpi = 40 px).
     */
    public static Drawable chipDrawable(Context ctx, int resId, int dp) {
        if (ctx == null || resId == 0) {
            return null;
        }
        int px = Math.max(8, Math.round(dp * ctx.getResources().getDisplayMetrics().density));
        String key = resId + "@" + px;
        Bitmap scaled = CACHE.get(key);
        if (scaled == null) {
            try {
                Bitmap source = BitmapFactory.decodeResource(ctx.getResources(), resId);
                if (source == null) {
                    return null;
                }
                scaled = Bitmap.createScaledBitmap(source, px, px, true);
                if (scaled != source) {
                    source.recycle();
                }
                CACHE.put(key, scaled);
            } catch (Exception e) {
                return null;
            } catch (OutOfMemoryError oom) {
                return null;
            }
        }
        BitmapDrawable drawable = new BitmapDrawable(ctx.getResources(), scaled);
        drawable.setBounds(0, 0, px, px);
        return drawable;
    }

    /** minúsculas y sin acentos ("Brasileirão" -> "brasileirao"). */
    private static String normalize(String value) {
        if (TextUtils.isEmpty(value)) {
            return "";
        }
        String n = Normalizer.normalize(value, Normalizer.Form.NFD)
                .replaceAll("\\p{InCombiningDiacriticalMarks}+", "")
                .toLowerCase(Locale.ROOT);
        return n.replaceAll("\\s+", " ").trim();
    }
}
