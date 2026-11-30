package tv.miptv.max.ui;

import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/** Horarios fijos en Ecuador (UTC-5, sin DST) y detección EN VIVO. API 25, sin java.time. */
public final class EcuTime {
    public static final TimeZone ECU = TimeZone.getTimeZone("America/Guayaquil");
    private static final TimeZone UTC = TimeZone.getTimeZone("UTC");
    private static final SimpleDateFormat ISO;
    private static final SimpleDateFormat TIME_ECU = new SimpleDateFormat("HH:mm", Locale.US);

    static {
        ISO = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssX", Locale.US); // X = API 24+
        ISO.setTimeZone(UTC);
        ISO.setLenient(false);
        TIME_ECU.setTimeZone(ECU);
    }

    private EcuTime() {}

    public static long parseIso(String s) {
        if (s == null || s.isEmpty()) return -1L;
        try {
            String clean = s.replaceFirst("\\.\\d{1,3}", "");
            Date d = ISO.parse(clean);
            return d == null ? -1L : d.getTime();
        } catch (ParseException e) { return -1L; }
    }

    public static synchronized String horaEcu(long ms) {
        return ms < 0 ? "--:--" : TIME_ECU.format(new Date(ms));
    }

    public enum Estado { FINALIZADO, EN_VIVO, PROXIMO }

    public static final class Info {
        public final Estado estado;
        public final long startMs;
        public final int minuto;
        public final String cuenta;
        Info(Estado e, long s, int m, String c) { estado=e; startMs=s; minuto=m; cuenta=c; }
    }

    private static final long EARLY = 5L * 60 * 1000;
    private static final long DURACION = 115L * 60 * 1000;

    public static Info clasificar(String iso, long now) {
        long start = parseIso(iso);
        if (start < 0) return new Info(Estado.PROXIMO, -1, 0, null);
        long end = start + DURACION;
        if (now >= start - EARLY && now <= end) {
            return new Info(Estado.EN_VIVO, start, (int) Math.max(0, (now - start) / 60000L), null);
        }
        if (now > end) return new Info(Estado.FINALIZADO, start, 0, null);
        long mins = (start - now) / 60000L;
        long h = mins / 60;
        String c = h >= 24 ? "Empieza en " + (h / 24) + " d " + (h % 24) + " h"
                : h > 0 ? "Empieza en " + h + " h " + (mins % 60) + " min"
                : "Empieza en " + Math.max(1, mins) + " min";
        return new Info(Estado.PROXIMO, start, 0, c);
    }
}
