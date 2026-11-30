package tv.miptv.max.core.net;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Thin singleton wrapper around OkHttp 3.12.x. All network access in the app
 * goes through here so timeouts and the browser User-Agent stay consistent.
 */
public final class Http {

    public static final String DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";

    private static final Http INSTANCE = new Http();

    private final OkHttpClient client;

    private Http() {
        client = new OkHttpClient.Builder()
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .writeTimeout(10, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .build();
    }

    public static Http get() {
        return INSTANCE;
    }

    /** GET with a browser User-Agent and an optional Referer header. */
    public String get(String url, String referer) throws IOException {
        Request.Builder builder = new Request.Builder()
                .url(url)
                .header("User-Agent", DEFAULT_USER_AGENT)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "es-ES,es;q=0.9,en;q=0.8");

        if (referer != null && !referer.isEmpty()) {
            builder.header("Referer", referer);
        }
        return execute(builder);
    }

    /** GET with arbitrary extra headers (used for HLS manifests/segments). */
    public String getWithHeaders(String url, Map<String, String> headers) throws IOException {
        Request.Builder builder = new Request.Builder()
                .url(url)
                .header("User-Agent", DEFAULT_USER_AGENT);
        if (headers != null) {
            for (Map.Entry<String, String> entry : headers.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    builder.header(entry.getKey(), entry.getValue());
                }
            }
        }
        return execute(builder);
    }

    private String execute(Request.Builder builder) throws IOException {
        Request request = builder.build();
        Response response = client.newCall(request).execute();
        try {
            if (!response.isSuccessful()) {
                throw new IOException("HTTP " + response.code() + " for " + request.url());
            }
            ResponseBody body = response.body();
            if (body == null) {
                throw new IOException("Empty response body for " + request.url());
            }
            return body.string();
        } finally {
            response.close();
        }
    }

    /** Exposes the raw client for callers that need a streaming response. */
    public OkHttpClient client() {
        return client;
    }
}
