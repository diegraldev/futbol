package tv.miptv.max.core.model;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Represents a football match scraped from one of the free-stream sources.
 * Stored as plain JSON in SharedPreferences, so keep it a simple POJO.
 */
public class Match {

    private String id = "";
    private String hora = "";
    private String kickoffIso = "";
    private String liga = "";
    private String local = "";
    private String visitante = "";
    private String pais = "";
    private String url = "";
    private int sourceCount = 0;
    private List<String> links = new ArrayList<>();
    /**
     * Fin de ciclo de vida que publica la fuente ({@code data-lifecycle-expires-at}
     * / {@code data-terminal-expires-at}, en epoch ms). {@code 0} = desconocido.
     * A partir de ese instante el evento ya no está en juego: NUNCA puede ser
     * "EN VIVO" (ver {@link tv.miptv.max.ui.EcuTime#clasificar}).
     */
    private long expiresAtMs = 0L;
    /**
     * Verdad externa (ESPN) de que el partido ya terminó. La agenda de
     * futbol-libre.app re-databa los partidos del día anterior con +24 h, así
     * que la hora de la fuente no basta para decidir si está en juego.
     */
    private boolean finalizado = false;

    public Match() {
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id == null ? "" : id;
    }

    public String getHora() {
        return hora;
    }

    public void setHora(String hora) {
        this.hora = hora == null ? "" : hora;
    }

    public String getKickoffIso() { return kickoffIso; }

    public void setKickoffIso(String iso) { this.kickoffIso = iso == null ? "" : iso; }

    public String getLiga() {
        return liga;
    }

    public void setLiga(String liga) {
        this.liga = liga == null ? "" : liga;
    }

    public String getLocal() {
        return local;
    }

    public void setLocal(String local) {
        this.local = local == null ? "" : local;
    }

    public String getVisitante() {
        return visitante;
    }

    public void setVisitante(String visitante) {
        this.visitante = visitante == null ? "" : visitante;
    }

    public String getPais() {
        return pais;
    }

    public void setPais(String pais) {
        this.pais = pais == null ? "" : pais;
    }

    public String getUrl() {
        return url;
    }

    public void setUrl(String url) {
        this.url = url == null ? "" : url;
    }

    public List<String> getLinks() {
        return links;
    }

    public void setLinks(List<String> links) {
        this.links = links == null ? new ArrayList<String>() : links;
    }

    /** Fin de ciclo publicado por la fuente (epoch ms) o {@code 0} si no lo da. */
    public long getExpiresAtMs() {
        return expiresAtMs;
    }

    public void setExpiresAtMs(long expiresAtMs) {
        this.expiresAtMs = expiresAtMs > 0L ? expiresAtMs : 0L;
    }

    /** {@code true} si una fuente externa confirma que el partido ya terminó. */
    public boolean isFinalizado() {
        return finalizado;
    }

    public void setFinalizado(boolean finalizado) {
        this.finalizado = finalizado;
    }

    public int getSourceCount() {
        return sourceCount;
    }

    public void setSourceCount(int sourceCount) {
        this.sourceCount = sourceCount < 0 ? 0 : sourceCount;
    }

    /**
     * Slug de futbol-libre.app: lo que sigue al último '/' de la URL, sin
     * fragmento (#...) ni query string (...).
     */
    public String getSlug() {
        if (url == null) return "";
        String s = url.trim();
        if (s.isEmpty()) return "";
        int slash = s.lastIndexOf('/');
        if (slash >= 0) s = s.substring(slash + 1);
        int hash = s.indexOf('#');
        if (hash >= 0) s = s.substring(0, hash);
        int query = s.indexOf('?');
        if (query >= 0) s = s.substring(0, query);
        return s.trim();
    }

    /**
     * Número real de fuentes anunciado por el scraper; si no se detectó, cae
     * al número de links descubiertos. <b>0 = sin fuentes</b>: desde el
     * 1-dic-2026 la agenda se completa con partidos de ESPN que no tienen un
     * proveedor asociado, y decir "1 fuente" ahí engañaba al usuario.
     */
    public int getEffectiveSourceCount() {
        if (sourceCount > 0) return sourceCount;
        return links == null ? 0 : links.size();
    }

    /**
     * {@code true} si el partido tiene al menos un enlace de proveedor: es
     * decir, si hoy se puede intentar reproducir. La UI usa esto para no
     * ofrecer partidos "Sin fuentes" (calendario de ESPN sin stream) como si
     * fueran reproducibles ni para contarlos en "En Vivo".
     */
    public boolean isPlayable() {
        return getEffectiveSourceCount() > 0;
    }

    /**
     * Nombres de los canales visibles ("URL|ESPN 2"), hasta 3, unidos por " · ".
     * Devuelve "" si ninguna entrada trae etiqueta.
     */
    public String getChannelSummary() {
        LinkedHashSet<String> names = new LinkedHashSet<>();
        if (links != null) {
            for (String link : links) {
                if (link == null) continue;
                int bar = link.indexOf('|');
                if (bar < 0) continue;
                String name = link.substring(bar + 1).trim();
                if (name.isEmpty()) continue;
                names.add(name);
                if (names.size() >= 3) break;
            }
        }
        StringBuilder sb = new StringBuilder();
        for (String name : names) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(name);
        }
        return sb.toString();
    }

    public void addLink(String link) {
        if (link != null && !link.isEmpty() && !links.contains(link)) {
            links.add(link);
        }
    }

    public String getTitle() {
        return local + " vs " + visitante;
    }

    @Override
    public String toString() {
        return getTitle();
    }
}
