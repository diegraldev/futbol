package tv.miptv.max.ui;

import android.app.AlertDialog;
import android.content.Intent;
import android.os.AsyncTask;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.List;

import tv.miptv.max.M3UExportActivity;
import tv.miptv.max.PlayerActivity;
import tv.miptv.max.R;
import tv.miptv.max.core.model.Match;
import tv.miptv.max.core.scraper.AgendaScraper;
import tv.miptv.max.core.storage.MatchStore;
import tv.miptv.max.server.HlsProxyService;

/** Main browse screen: a 4-column grid of today's matches. */
public class MainActivity extends AppCompatActivity implements MatchAdapter.OnMatchClickListener {

    private RecyclerView recyclerView;
    private ProgressBar progressBar;
    private MatchAdapter adapter;
    private Button btnExportar;
    private Button btnFuentes;
    private Button btnRecargar;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        recyclerView = findViewById(R.id.recyclerMatches);
        progressBar = findViewById(R.id.progressBar);
        btnExportar = findViewById(R.id.btnExportar);
        btnFuentes = findViewById(R.id.btnFuentes);
        btnRecargar = findViewById(R.id.btnRecargar);

        adapter = new MatchAdapter(this);
        recyclerView.setLayoutManager(new GridLayoutManager(this, 4));
        recyclerView.setAdapter(adapter);
        recyclerView.setItemViewCacheSize(6);

        // Instant offline cache while the network refresh runs.
        List<Match> cached = MatchStore.load(this);
        if (!cached.isEmpty()) {
            adapter.submitList(cached);
        }

        btnRecargar.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cargarPartidos();
            }
        });
        btnExportar.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, M3UExportActivity.class));
            }
        });
        btnFuentes.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mostrarConfiguracionFuentes();
            }
        });

        // Keep the LAN proxy alive for TiviMate.
        startService(new Intent(this, HlsProxyService.class));

        cargarPartidos();
    }

    private void cargarPartidos() {
        progressBar.setVisibility(View.VISIBLE);
        new LoadMatchesTask().execute();
    }

    @Override
    public void onMatchClick(Match match) {
        Intent intent = new Intent(this, PlayerActivity.class);
        intent.putExtra("match_url", match.getUrl());
        intent.putExtra("match_title", match.getTitle());
        startActivity(intent);
    }

    private void mostrarConfiguracionFuentes() {
        String[] sources = MatchStore.loadSources(this);
        if (sources == null || sources.length == 0) {
            sources = AgendaScraper.DEFAULT_SOURCES;
        }
        final EditText input = new EditText(this);
        StringBuilder sb = new StringBuilder();
        for (String s : sources) {
            sb.append(s).append('\n');
        }
        input.setText(sb.toString());
        input.setSingleLine(false);
        input.setLines(6);

        new AlertDialog.Builder(this)
                .setTitle(R.string.config_fuentes_title)
                .setMessage(R.string.config_fuentes_msg)
                .setView(input)
                .setPositiveButton(android.R.string.ok,
                        (dialog, which) -> {
                            String value = input.getText().toString();
                            String[] lines = value.split("\\n");
                            List<String> cleaned = new ArrayList<>();
                            for (String line : lines) {
                                if (line != null && !line.trim().isEmpty()) {
                                    cleaned.add(line.trim());
                                }
                            }
                            if (!cleaned.isEmpty()) {
                                MatchStore.saveSources(MainActivity.this,
                                        cleaned.toArray(new String[0]));
                                Toast.makeText(MainActivity.this,
                                        R.string.fuentes_guardadas, Toast.LENGTH_SHORT).show();
                                cargarPartidos();
                            }
                        })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private class LoadMatchesTask extends AsyncTask<Void, Void, List<Match>> {
        @Override
        protected List<Match> doInBackground(Void... voids) {
            String[] sources = MatchStore.loadSources(MainActivity.this);
            List<Match> matches = sources == null
                    ? AgendaScraper.scrapeAll()
                    : AgendaScraper.scrapeAll(sources);
            if (matches != null && !matches.isEmpty()) {
                AgendaScraper.sortByLeague(matches);   // 5 grandes ligas primero, OTROS al final
                MatchStore.save(MainActivity.this, matches);
            }
            return matches;
        }

        @Override
        protected void onPostExecute(List<Match> matches) {
            progressBar.setVisibility(View.GONE);
            if (matches == null || matches.isEmpty()) {
                List<Match> cached = MatchStore.load(MainActivity.this);
                if (!cached.isEmpty()) {
                    AgendaScraper.sortByLeague(cached);
                    adapter.submitList(cached);
                    Toast.makeText(MainActivity.this,
                            R.string.sin_conexion_cache, Toast.LENGTH_LONG).show();
                } else {
                    Toast.makeText(MainActivity.this,
                            R.string.sin_partidos, Toast.LENGTH_LONG).show();
                }
                return;
            }
            adapter.submitList(matches);
            Toast.makeText(MainActivity.this,
                    getString(R.string.partidos_cargados, matches.size()),
                    Toast.LENGTH_SHORT).show();
        }
    }
}
