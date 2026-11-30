package tv.miptv.max.ui;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.drawable.BitmapDrawable;
import android.content.res.Resources;
import android.text.TextPaint;

import java.util.Locale;

/**
 * Escudo procedural: un círculo con color determinista por el nombre del
 * equipo y sus iniciales, renderizado en un Bitmap pequeño (96x96).
 * Cero red, cero dependencias, inmune al DNS filter y sin riesgo de OOM.
 */
public final class CrestDrawable {

    private static final int[] PALETTE = {
            0xFF1976D2, 0xFFC62828, 0xFF2E7D32, 0xFFEF6C00,
            0xFF6A1B9A, 0xFF00838F, 0xFFAD1457, 0xFF4527A0,
            0xFF1565C0, 0xFFB71C1C, 0xFF1B5E20, 0xFFE65100,
            0xFF4A148C, 0xFF006064, 0xFF880E4F, 0xFF311B92
    };

    private CrestDrawable() {}

    public static BitmapDrawable create(Resources res, String teamName) {
        String name = teamName == null ? "?" : teamName.trim();
        String[] words = name.split("\\s+");
        String initials;
        if (words.length >= 2) {
            initials = ("" + words[0].charAt(0) + words[words.length - 1].charAt(0))
                    .toUpperCase(Locale.US);
        } else {
            initials = name.isEmpty() ? "?" : ("" + name.charAt(0)).toUpperCase(Locale.US);
        }

        int size = 96;
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);

        int color = PALETTE[Math.abs(name.hashCode()) % PALETTE.length];
        Paint circle = new Paint(Paint.ANTI_ALIAS_FLAG);
        circle.setColor(color);
        circle.setStyle(Paint.Style.FILL);
        c.drawCircle(size / 2f, size / 2f, size / 2f - 2, circle);

        Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        ring.setColor(Color.WHITE);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(3f);
        c.drawCircle(size / 2f, size / 2f, size / 2f - 3, ring);

        TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        text.setColor(Color.WHITE);
        text.setTextAlign(Paint.Align.CENTER);
        text.setFakeBoldText(true);
        text.setTextSize(initials.length() > 1 ? 38f : 50f);
        Rect bounds = new Rect();
        text.getTextBounds(initials, 0, initials.length(), bounds);
        float y = size / 2f - (bounds.top + bounds.bottom) / 2f;
        c.drawText(initials, size / 2f, y, text);

        BitmapDrawable d = new BitmapDrawable(res, bmp);
        d.setBounds(0, 0, size, size);
        return d;
    }
}
