package tv.miptv.max.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.LruCache;

import java.io.InputStream;
import java.text.Normalizer;
import java.util.Locale;

/**
 * Escudos REALES incluidos en assets/crests/ (pack luukhopman/football-logos).
 * Cero red: inmune al DNS filter. LruCache pequeña para no castigar 1.5 GB RAM.
 * Si un equipo no tiene escudo en el pack, el adapter cae al escudo procedural.
 */
public final class CrestCache {

    private final Context ctx;
    private final LruCache<String, Bitmap> cache;

    public CrestCache(Context appCtx) {
        ctx = appCtx.getApplicationContext();
        cache = new LruCache<String, Bitmap>(32) {
            @Override protected int sizeOf(String key, Bitmap b) {
                return b.getByteCount();
            }
        };
    }

    public Bitmap get(String teamName) {
        if (teamName == null) return null;
        String slug = slug(teamName);
        Bitmap bmp = cache.get(slug);
        if (bmp != null) return bmp;
        try {
            InputStream is = ctx.getAssets().open("crests/" + slug + ".png");
            try {
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inPreferredConfig = Bitmap.Config.RGB_565;
                o.inSampleSize = 1;
                bmp = BitmapFactory.decodeStream(is, null, o);
                if (bmp != null) cache.put(slug, bmp);
                return bmp;
            } finally {
                is.close();
            }
        } catch (Exception e) {
            return null; // no hay escudo real -> fallback a iniciales
        }
    }

    private static String slug(String s) {
        String n = Normalizer.normalize(s, Normalizer.Form.NFD)
                .replaceAll("\\p{InCombiningDiacriticalMarks}+", "")
                .toLowerCase(Locale.ROOT);
        n = n.replaceAll("\\b(fc|afc|jk|cf|rcd|club|de|the)\\b", " ").trim();
        n = n.replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
        if (n.equals("besiktas")) return "besiktas";
        if (n.equals("oman")) return "oman";
        return n;
    }
}
