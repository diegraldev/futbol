package tv.miptv.max.ui;

import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

import tv.miptv.max.core.model.Match;

/** Horarios fijos en Ecuador (UTC-5, sin DST) y detección EN VIVO. API 25, sin java.time. */
public final class EcuTime {
    public static final TimeZone ECU = TimeZone.getTimeZone("America/Guayaquil");
    private static final TimeZone UTC = TimeZone.getTimeZone("UTC");
    private static final SimpleDateFormat ISO;
    private static final SimpleDateFormat ISO_MIN;
    private static final SimpleDateFormat ISO_OUT;
    private static final SimpleDateFormat TIME_ECU = new SimpleDateFormat("HH:mm", Locale.US);
    private static final SimpleDateFormat DATE_ECU = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
    private static final SimpleDateFormat DATE_UTC = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
    /** Fecha + hora "de pared" en Ecuador que publican las agendas en JSON. */
    private static final SimpleDateFormat DATE_HOUR_ECU =
            new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);

    private static final long DAY_MS = 24L * 60L * 60L * 1000L;

    static {
        ISO = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssX", Locale.US); // X = API 24+
        ISO.setTimeZone(UTC);
        ISO.setLenient(false);
        // ESPN publica "2026-11-30T01:07Z" (sin segundos).
        ISO_MIN = new SimpleDateFormat("yyyy-MM-dd'T'HH:mmX", Locale.US);
        ISO_MIN.setTimeZone(UTC);
        ISO_MIN.setLenient(false);
        ISO_OUT = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
        ISO_OUT.setTimeZone(UTC);
        TIME_ECU.setTimeZone(ECU);
        DATE_ECU.setTimeZone(ECU);
        DATE_UTC.setTimeZone(UTC);
        DATE_HOUR_ECU.setTimeZone(ECU);
        DATE_HOUR_ECU.setLenient(false);
    }

    private EcuTime() {}

    /** SimpleDateFormat no es thread-safe: el parseo se serializa. */
    public static synchronized long parseIso(String s) {
        if (s == null || s.isEmpty()) return -1L;
        String clean = s.replaceFirst("\\.\\d{1,3}", "").trim();
        try {
            Date d = ISO.parse(clean);
            if (d != null) return d.getTime();
        } catch (ParseException ignored) {
            // Sin segundos (formato de ESPN): probamos la variante corta.
        }
        try {
            Date d = ISO_MIN.parse(clean);
            return d == null ? -1L : d.getTime();
        } catch (ParseException e) { return -1L; }
    }

    /** Instante -> ISO 8601 UTC ("2026-11-30T23:30:00Z"). */
    public static synchronized String isoUtc(long ms) {
        return ms < 0 ? "" : ISO_OUT.format(new Date(ms));
    }

    /**
     * Fecha ("2026-12-01") + hora de pared en Ecuador ("20:30" o "20:30:00")
     * -> instante UTC. Las agendas en JSON (api.wqxag.com) publican la hora ya
     * convertida a UTC-5, así que se interpreta en {@link #ECU} y no en UTC.
     * Devuelve -1 si el texto no es válido.
     */
    public static synchronized long parseEcuDateTime(String fecha, String hora) {
        if (fecha == null || hora == null) return -1L;
        String f = fecha.trim();
        String h = hora.trim();
        if (f.isEmpty() || h.isEmpty()) return -1L;
        if (h.length() == 5) h = h + ":00";      // "20:30" -> "20:30:00"
        if (h.length() != 8) return -1L;
        try {
            Date d = DATE_HOUR_ECU.parse(f + " " + h);
            return d == null ? -1L : d.getTime();
        } catch (ParseException e) {
            return -1L;
        }
    }

    /** Día calendario UTC ("yyyy-MM-dd") de un instante. */
    public static synchronized String fechaUtc(long ms) {
        return ms < 0 ? "" : DATE_UTC.format(new Date(ms));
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

    /** Clasificación por hora de inicio, sin datos de ciclo de vida. */
    public static Info clasificar(String iso, long now) {
        return clasificar(iso, 0L, false, now);
    }

    /** Clasificación de un partido completo (hora + fin de ciclo + veredicto externo). */
    public static Info clasificar(Match match, long now) {
        if (match == null) return new Info(Estado.PROXIMO, -1, 0, null);
        return clasificar(match.getKickoffIso(), match.getExpiresAtMs(), match.isFinalizado(), now);
    }

    /**
     * Clasifica un partido.
     *
     * <p>La regla del "EN VIVO" ya no es una apuesta por la hora: futbol-libre.app
     * re-databa los partidos del día anterior con {@code +24 h}, así que un
     * partido de ayer reaparecía con la hora de hoy y se pintaba "EN VIVO 11'"
     * (y el stream mostraba el post-partido). Ahora basta con que la fuente
     * declare el fin de ciclo ({@code expiresAtMs}) o que una fuente externa
     * (ESPN) confirme el final para que el partido sea FINALIZADO.</p>
     *
     * @param expiresAtMs fin de ciclo publicado por la fuente (epoch ms, 0 = sin dato)
     * @param finalizado  veredicto externo: el partido ya se jugó
     */
    public static Info clasificar(String iso, long expiresAtMs, boolean finalizado, long now) {
        long start = parseIso(iso);
        if (start < 0) return new Info(Estado.PROXIMO, -1, 0, null);
        if (finalizado) return new Info(Estado.FINALIZADO, start, 0, null);

        long end = start + DURACION;
        boolean hayCiclo = expiresAtMs > 0L;
        if (hayCiclo) {
            // Ciclo vencido => el evento ya salió del aire, jamás "EN VIVO".
            if (now >= expiresAtMs) return new Info(Estado.FINALIZADO, start, 0, null);
            // Ciclo incoherente (termina antes de empezar): fila muerta.
            if (expiresAtMs < start) return new Info(Estado.FINALIZADO, start, 0, null);
            // El ciclo manda sobre la duración teórica: si la fuente dice que
            // termina antes de 115 min, se respeta.
            end = Math.min(end, expiresAtMs);
        }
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
