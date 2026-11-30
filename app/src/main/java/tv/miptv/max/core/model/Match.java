package tv.miptv.max.core.model;

import java.util.ArrayList;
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
    private List<String> links = new ArrayList<>();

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
