package tv.miptv.max;

import android.Manifest;
import android.content.pm.PackageManager;
import android.os.AsyncTask;
import android.os.Bundle;
import android.os.Environment;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import java.io.File;
import java.io.FileWriter;
import java.io.Writer;
import java.util.List;

import tv.miptv.max.core.model.Match;
import tv.miptv.max.core.playlist.M3UParser;
import tv.miptv.max.core.storage.MatchStore;

/** Exports the cached agenda to /sdcard/Download/miptv-max.m3u for TiviMate. */
public class M3UExportActivity extends AppCompatActivity {

    private static final int PERM_REQUEST = 42;
    private static final String FILE_NAME = "miptv-max.m3u";

    private TextView textResult;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_export);
        textResult = findViewById(R.id.textExportResult);

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this,
                    new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, PERM_REQUEST);
        } else {
            exportar();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == PERM_REQUEST
                && grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            exportar();
        } else {
            // API 25: fall back to app-private storage if the user declines.
            exportarPrivado();
        }
    }

    private void exportar() {
        File dir = new File(Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS).toString());
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        exportarA(new File(dir, FILE_NAME), false);
    }

    private void exportarPrivado() {
        exportarA(new File(getExternalFilesDir(null), FILE_NAME), true);
    }

    private void exportarA(final File file, final boolean privado) {
        new AsyncTask<Void, Void, Boolean>() {
            private String error = null;

            @Override
            protected Boolean doInBackground(Void... voids) {
                try {
                    List<Match> matches = MatchStore.load(M3UExportActivity.this);
                    if (matches == null || matches.isEmpty()) {
                        matches = tv.miptv.max.core.scraper.AgendaScraper.scrapeAll();
                        if (!matches.isEmpty()) {
                            MatchStore.save(M3UExportActivity.this, matches);
                        }
                    }
                    Writer writer = new FileWriter(file, false);
                    try {
                        for (Match match : matches) {
                            String referer = match.getUrl();
                            String channelUrl = "http://127.0.0.1:48914/live/manifest.m3u8"
                                    + "?id=" + enc(match.getId())
                                    + "&url=" + enc(match.getUrl())
                                    + "&referer=" + enc(referer);
                            String group = match.getLiga().isEmpty()
                                    ? "SPORTS ★" : match.getLiga();
                            String safeTitle = match.getTitle()
                                    .replace("\"", "").replace("\n", " ").replace("\r", " ");
                            writer.write("#EXTINF:-1 tvg-id=\"" + match.getId()
                                    + "\" tvg-name=\"" + safeTitle
                                    + "\" tvg-logo=\"\" group-title=\"" + group
                                    + "\"," + safeTitle + "\n");
                            writer.write(channelUrl + "\n");
                        }
                    } finally {
                        writer.close();
                    }
                    return true;
                } catch (Exception e) {
                    error = e.getMessage();
                    return false;
                }
            }

            @Override
            protected void onPostExecute(Boolean ok) {
                if (ok) {
                    String path = file.getAbsolutePath();
                    textResult.setText(getString(R.string.export_ok, path));
                    Toast.makeText(M3UExportActivity.this,
                            R.string.export_ok_short, Toast.LENGTH_LONG).show();
                } else {
                    textResult.setText(getString(R.string.export_error, error));
                    Toast.makeText(M3UExportActivity.this,
                            R.string.export_error_short, Toast.LENGTH_LONG).show();
                }
            }
        }.execute();
    }

    private static String enc(String s) {
        try {
            return java.net.URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (Exception e) {
            return s == null ? "" : s;
        }
    }
}
