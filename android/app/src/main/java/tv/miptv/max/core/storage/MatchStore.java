package tv.miptv.max.core.storage;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

import tv.miptv.max.core.model.Match;

/**
 * Offline cache of the last successfully scraped agenda, persisted as a simple
 * JSON array inside SharedPreferences.
 */
public final class MatchStore {

    private static final String PREFS = "miptv_max_store";
    private static final String KEY_MATCHES = "matches_json";
    private static final String KEY_SOURCES = "sources_json";
    private static final String KEY_UPDATED = "updated_at";

    private MatchStore() {
    }

    public static void save(Context context, List<Match> matches) {
        if (context == null || matches == null) {
            return;
        }
        try {
            JSONArray array = new JSONArray();
            for (Match m : matches) {
                JSONObject obj = new JSONObject();
                obj.put("id", m.getId());
                obj.put("hora", m.getHora());
                obj.put("kickoffIso", m.getKickoffIso());
                obj.put("liga", m.getLiga());
                obj.put("local", m.getLocal());
                obj.put("visitante", m.getVisitante());
                obj.put("pais", m.getPais());
                obj.put("url", m.getUrl());
                obj.put("sourceCount", m.getSourceCount());
                obj.put("expiresAtMs", m.getExpiresAtMs());
                obj.put("finalizado", m.isFinalizado());
                JSONArray links = new JSONArray();
                for (String link : m.getLinks()) {
                    links.put(link);
                }
                obj.put("links", links);
                array.put(obj);
            }
            SharedPreferences sp = prefs(context);
            sp.edit()
                    .putString(KEY_MATCHES, array.toString())
                    .putLong(KEY_UPDATED, System.currentTimeMillis())
                    .apply();
        } catch (Exception ignored) {
            // Cache is best-effort; never break the UI if serialization fails.
        }
    }

    public static List<Match> load(Context context) {
        List<Match> result = new ArrayList<>();
        if (context == null) {
            return result;
        }
        try {
            String json = prefs(context).getString(KEY_MATCHES, "");
            if (json == null || json.isEmpty()) {
                return result;
            }
            JSONArray array = new JSONArray(json);
            for (int i = 0; i < array.length(); i++) {
                JSONObject obj = array.getJSONObject(i);
                Match m = new Match();
                m.setId(obj.optString("id", ""));
                m.setHora(obj.optString("hora", ""));
                m.setKickoffIso(obj.optString("kickoffIso", ""));
                m.setLiga(obj.optString("liga", ""));
                m.setLocal(obj.optString("local", ""));
                m.setVisitante(obj.optString("visitante", ""));
                m.setPais(obj.optString("pais", ""));
                m.setUrl(obj.optString("url", ""));
                m.setSourceCount(obj.optInt("sourceCount", 0));
                m.setExpiresAtMs(obj.optLong("expiresAtMs", 0L));
                m.setFinalizado(obj.optBoolean("finalizado", false));
                JSONArray links = obj.optJSONArray("links");
                List<String> list = new ArrayList<>();
                if (links != null) {
                    for (int j = 0; j < links.length(); j++) {
                        list.add(links.optString(j));
                    }
                }
                m.setLinks(list);
                result.add(m);
            }
        } catch (Exception ignored) {
            return new ArrayList<>();
        }
        return result;
    }

    public static long lastUpdated(Context context) {
        return context == null ? 0L : prefs(context).getLong(KEY_UPDATED, 0L);
    }

    public static void saveSources(Context context, String[] sources) {
        if (context == null) {
            return;
        }
        try {
            JSONArray array = new JSONArray();
            if (sources != null) {
                for (String s : sources) {
                    if (s != null && !s.trim().isEmpty()) array.put(s.trim());
                }
            }
            prefs(context).edit().putString(KEY_SOURCES, array.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    public static String[] loadSources(Context context) {
        if (context == null) {
            return null;
        }
        try {
            String json = prefs(context).getString(KEY_SOURCES, "");
            if (json == null || json.isEmpty()) {
                return null;
            }
            JSONArray array = new JSONArray(json);
            String[] out = new String[array.length()];
            for (int i = 0; i < array.length(); i++) {
                out[i] = array.optString(i);
            }
            return out;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
