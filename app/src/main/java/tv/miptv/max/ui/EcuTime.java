package tv.miptv.max.ui;

import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/** Horarios fijos en Ecuador (UTC-5, sin DST) y detección EN VIVO. API 25, sin java.time. */
public final class EcuTime {
    public static final TimeZone ECU = TimeZone.getTimeZone("America/Guayaquil");
    private static final TimeZone UTC = TimeZone.getTimeZone("UTC");
    private static final SimpleDateFormat ISO;
    private static final SimpleDateFormat TIME_ECU = new SimpleDateFormat("HH:mm", Locale.US);
    private static final SimpleDateFormat DATE_ECU = new SimpleDateFormat("yyyy-MM-dd", Locale.US);

    private static final long DAY_MS = 24L * 60L * 60L * 1000L;

    static {
        ISO = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssX", Locale.US); // X = API 24+
        ISO.setTimeZone(UTC);
        ISO.setLenient(false);
        TIME_ECU.setTimeZone(ECU);
        DATE_ECU.setTimeZone(ECU);
    }

    private EcuTime() {}

    /** SimpleDateFormat no es thread-safe: el parseo se serializa. */
    public static synchronized long parseIso(String s) {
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

    /** Fecha calendario de Ecuador ("yyyy-MM-dd") para un instante dado. */
    public static synchronized String fechaEcu(long ms) {
        if (ms < 0) return "";
        return DATE_ECU.format(new Date(ms));
    }

    /** Hora actual en Ecuador ("HH:mm"). */
    public static synchronized String ahoraEcu() {
        return TIME_ECU.format(new Date(System.currentTimeMillis()));
    }

    /**
     * Diferencia en días de calendario (zona Ecuador) entre la fecha del ISO y
     * ahora: -1 = ayer, 0 = hoy, 1 = mañana, 99 = fuera de rango o inválido.
     */
    public static int dayOffsetEcu(String iso, long nowMs) {
        long start = parseIso(iso);
        if (start < 0) return 99;
        long now = nowMs < 0 ? System.currentTimeMillis() : nowMs;
        long matchDay = startOfDayEcu(start);
        long today = startOfDayEcu(now);
        long diffDays = Math.round((today - matchDay) / (double) DAY_MS);
        if (diffDays == 1L) return -1;
        if (diffDays == 0L) return 0;
        if (diffDays == -1L) return 1;
        return 99;
    }

    /** Medianoche (00:00:00.000) del día calendario de Ecuador que contiene ms. */
    private static long startOfDayEcu(long ms) {
        Calendar c = Calendar.getInstance(ECU, Locale.US);
        c.setTimeInMillis(ms);
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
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
