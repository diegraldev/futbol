package tv.miptv.max.ui;

import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.BitmapDrawable;
import android.text.TextPaint;
import android.util.LruCache;

import java.util.Locale;

/**
 * Escudo procedural (cuando el pack offline no tiene el equipo): emblema circular
 * con gradiente vertical oscuro->brillante, anillo metálico interior e iniciales
 * en negrita. Se renderiza a 96x96 en ARGB_8888 (~36 KB) y se guarda en una
 * {@link LruCache} estática de 64 entradas, así el scroll del D-pad nunca vuelve
 * a asignar Bitmaps en cada bind.
 */
public final class CrestDrawable {

    private static final int SIZE = 96;

    /** 64 emblemas x ~36 KB ≈ 2.3 MB: holgado para 1.5 GB de RAM. */
    private static final LruCache<String, Bitmap> CACHE = new LruCache<String, Bitmap>(64);

    /** Colores base del emblema; se aclaran/oscurecen por equipo de forma determinista. */
    private static final int[] PALETTE = {
            0xFF1976D2, 0xFFC62828, 0xFF2E7D32, 0xFFEF6C00,
            0xFF6A1B9A, 0xFF00838F, 0xFFAD1457, 0xFF4527A0,
            0xFF1565C0, 0xFFB71C1C, 0xFF1B5E20, 0xFFE65100,
            0xFF4A148C, 0xFF006064, 0xFF880E4F, 0xFF311B92
    };

    private CrestDrawable() {
    }

    /** Iniciales visibles del equipo (1-2 letras). */
    public static String initials(String teamName) {
        String name = teamName == null ? "" : teamName.trim();
        if (name.isEmpty()) return "?";
        String[] words = name.split("\\s+");
        if (words.length >= 2) {
            char a = firstLetter(words[0]);
            char b = firstLetter(words[words.length - 1]);
            String s = ("" + a + b).trim();
            return s.isEmpty() ? "?" : s.toUpperCase(Locale.US);
        }
        return ("" + name.charAt(0)).toUpperCase(Locale.US);
    }

    private static char firstLetter(String word) {
        for (int i = 0; i < word.length(); i++) {
            char c = word.charAt(i);
            if (Character.isLetterOrDigit(c)) return c;
        }
        return ' ';
    }

    /** Bitmap cacheado (no compartir entre ImageViews que luego cambien: es inmutable). */
    public static Bitmap bitmap(String teamName) {
        String key = teamName == null ? "?" : teamName.trim().toLowerCase(Locale.ROOT);
        Bitmap cached = CACHE.get(key);
        if (cached != null) return cached;
        Bitmap bmp = render(teamName);
        CACHE.put(key, bmp);
        return bmp;
    }

    public static BitmapDrawable create(Resources res, String teamName) {
        BitmapDrawable d = new BitmapDrawable(res, bitmap(teamName));
        d.setBounds(0, 0, SIZE, SIZE);
        return d;
    }

    private static Bitmap render(String teamName) {
        String name = teamName == null ? "?" : teamName.trim();
        String text = initials(name);

        Bitmap bmp = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);

        int base = PALETTE[Math.abs(hash(name)) % PALETTE.length];
        int top = darken(base, 0.45f);
        int bottom = brighten(base, 0.20f);
        float cx = SIZE / 2f;
        float cy = SIZE / 2f;
        float radius = SIZE / 2f - 2f;

        // 1) Cuerpo del emblema: gradiente vertical oscuro -> brillante.
        Paint body = new Paint(Paint.ANTI_ALIAS_FLAG);
        body.setStyle(Paint.Style.FILL);
        body.setShader(new LinearGradient(0f, 2f, 0f, SIZE - 2f, top, bottom, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, radius, body);

        // 2) Anillo metálico exterior (oscuro) + interior (claro) = relieve sutil.
        Paint ringDark = new Paint(Paint.ANTI_ALIAS_FLAG);
        ringDark.setStyle(Paint.Style.STROKE);
        ringDark.setStrokeWidth(4f);
        ringDark.setColor(0x66000000);
        c.drawCircle(cx, cy, radius - 1f, ringDark);

        Paint ringLight = new Paint(Paint.ANTI_ALIAS_FLAG);
        ringLight.setStyle(Paint.Style.STROKE);
        ringLight.setStrokeWidth(2f);
        ringLight.setColor(0x59FFFFFF);
        c.drawCircle(cx, cy, radius - 5f, ringLight);

        // 3) Brillo superior tenue tipo cristal (una sola pasada, barato).
        Paint gloss = new Paint(Paint.ANTI_ALIAS_FLAG);
        gloss.setStyle(Paint.Style.FILL);
        gloss.setShader(new LinearGradient(0f, 6f, 0f, SIZE * 0.55f,
                0x33FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, radius - 6f, gloss);

        // 4) Iniciales nítidas, en negrita y con sombra para leerse desde 3 m.
        TextPaint letters = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        letters.setColor(Color.WHITE);
        letters.setTextAlign(Paint.Align.CENTER);
        letters.setFakeBoldText(true);
        letters.setTextSize(text.length() > 1 ? 38f : 50f);
        letters.setShadowLayer(2.5f, 0f, 1.5f, 0x99000000);

        Rect bounds = new Rect();
        letters.getTextBounds(text, 0, text.length(), bounds);
        float y = cy - (bounds.top + bounds.bottom) / 2f;
        c.drawText(text, cx, y, letters);

        return bmp;
    }

    private static int hash(String s) {
        return s == null ? 0 : s.hashCode();
    }

    private static int darken(int color, float factor) {
        int r = (int) (Color.red(color) * (1f - factor));
        int g = (int) (Color.green(color) * (1f - factor));
        int b = (int) (Color.blue(color) * (1f - factor));
        return Color.rgb(clamp(r), clamp(g), clamp(b));
    }

    private static int brighten(int color, float factor) {
        int r = (int) (Color.red(color) + (255 - Color.red(color)) * factor);
        int g = (int) (Color.green(color) + (255 - Color.green(color)) * factor);
        int b = (int) (Color.blue(color) + (255 - Color.blue(color)) * factor);
        return Color.rgb(clamp(r), clamp(g), clamp(b));
    }

    private static int clamp(int v) {
        return v < 0 ? 0 : (v > 255 ? 255 : v);
    }
}
