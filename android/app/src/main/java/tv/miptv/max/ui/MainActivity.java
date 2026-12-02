package tv.miptv.max.ui;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import tv.miptv.max.M3UExportActivity;
import tv.miptv.max.PlayerActivity;
import tv.miptv.max.R;
import tv.miptv.max.core.model.LiveChannel;
import tv.miptv.max.core.model.Match;
import tv.miptv.max.core.scraper.AgendaScraper;
import tv.miptv.max.core.storage.MatchStore;
import tv.miptv.max.server.HlsProxyService;

/**
 * Pantalla principal "10-foot" para Fire TV: tabs de día/modo (incl. Canales
 * 24/7), chips de liga con emblema y grid de 3 columnas. Sin hero card: el grid
 * arranca justo bajo los filtros para ver más partidos de un vistazo.
 *
 * <p>Concurrencia: {@link java.util.concurrent.ExecutorService} + {@link Handler}
 * en el hilo principal (nada de AsyncTask, deprecado en API 30).
 * <p>Refresco: un ticker de 60 s actualiza el reloj de Ecuador y los minutos
 * EN VIVO sin recargar la agenda.
 */
public class MainActivity extends AppCompatActivity
        implements MatchAdapter.OnMatchClickListener, ChannelAdapter.OnChannelClickListener {

    private static final int MODE_LIVE = 0;
    private static final int MODE_TODAY = 1;
    private static final int MODE_TOMORROW = 2;
    private static final int MODE_YESTERDAY = 3;
    private static final int MODE_CHANNELS = 4;

    private static final String CAT_ALL = "ALL";
    private static final long TICK_MS = 60L * 1000L;

    private final List<Match> allMatches = new ArrayList<>();
    private final List<LiveChannel> allChannels = new ArrayList<>();
    private List<Match> currentMatches = new ArrayList<>();

    private int mode = MODE_TODAY;
    private String league = CAT_ALL;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private ExecutorService executor;
    private CrestCache crestCache;

    private RecyclerView recyclerView;
    private GridLayoutManager layoutManager;
    private GridLayoutManager channelLayoutManager;
    private ProgressBar progressBar;
    private TextView textEmpty;
    private TextView textClockEcu;
    private TextView textStatusSummary;

    private TextView tabLive;
    private TextView tabToday;
    private TextView tabTomorrow;
    private TextView tabYesterday;
    private TextView tabChannels;
    private View leagueChipsRow;

    private final List<TextView> leagueChips = new ArrayList<>();
    private final List<String> leagueChipValues = new ArrayList<>();

    private MatchAdapter matchAdapter;
    private ChannelAdapter channelAdapter;

    private boolean initialFocusDone = false;

    /**
     * Orden de presentación: primero los partidos con proveedor (se pueden
     * abrir), después el resto. Es estable, así que dentro de cada grupo se
     * conserva el orden por estado/liga/hora de {@link AgendaScraper#sortByLeague}.
     */
    private static final Comparator<Match> PLAYABLE_FIRST = new Comparator<Match>() {
        @Override
        public int compare(Match a, Match b) {
            return playableRank(a) - playableRank(b);
        }
    };

    private static int playableRank(Match match) {
        return match != null && match.isPlayable() ? 0 : 1;
    }

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            long now = System.currentTimeMillis();
            updateClock();
            if (mode == MODE_CHANNELS) {
                ui.postDelayed(this, TICK_MS);
                return;
            }
            updateLiveTabCount();
            // Re-pinta minutos EN VIVO / cuentas atrás de las cards visibles.
            if (!currentMatches.isEmpty()) {
                matchAdapter.notifyDataSetChanged();
            }
            ui.postDelayed(this, TICK_MS);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        crestCache = new CrestCache(this);
        executor = Executors.newSingleThreadExecutor();

        bindViews();
        wireTabs();
        wireLeagueChips();
        wireActions();

        matchAdapter = new MatchAdapter(crestCache, this);
        channelAdapter = new ChannelAdapter(this);

        layoutManager = new GridLayoutManager(this, 3);
        channelLayoutManager = new GridLayoutManager(this, 4);
        recyclerView.setLayoutManager(layoutManager);
        recyclerView.setAdapter(matchAdapter);
        recyclerView.setItemViewCacheSize(8);

        updateClock();

        // Canales 24/7 curados: instantáneos, sin red.
        applyChannels(loadDefaultChannels());

        // Caché offline: pinta algo útil mientras la red responde.
        List<Match> cached = AgendaScraper.filterCatalog(MatchStore.load(this));
        if (!cached.isEmpty()) {
            applyMatches(cached);
        } else {
            refresh();
        }

        // Proxy LAN para TiviMate (se mantiene vivo).
        startService(new Intent(this, HlsProxyService.class));

        cargarPartidos();
        ui.post(ticker);
    }

    // ------------------------------------------------------------------ views

    private void bindViews() {
        recyclerView = findViewById(R.id.recyclerMatches);
        progressBar = findViewById(R.id.progressBar);
        textEmpty = findViewById(R.id.textEmpty);
        textClockEcu = findViewById(R.id.textClockEcu);
        textStatusSummary = findViewById(R.id.textStatusSummary);

        tabLive = findViewById(R.id.tabLive);
        tabToday = findViewById(R.id.tabToday);
        tabTomorrow = findViewById(R.id.tabTomorrow);
        tabYesterday = findViewById(R.id.tabYesterday);
        tabChannels = findViewById(R.id.tabChannels);
        leagueChipsRow = findViewById(R.id.leagueChipsRow);
    }

    private void wireTabs() {
        tabLive.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { switchMode(MODE_LIVE); }
        });
        tabToday.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { switchMode(MODE_TODAY); }
        });
        tabTomorrow.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { switchMode(MODE_TOMORROW); }
        });
        tabYesterday.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { switchMode(MODE_YESTERDAY); }
        });
        tabChannels.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { switchMode(MODE_CHANNELS); }
        });
    }

    private void wireLeagueChips() {
        addChip(R.id.chipAll, CAT_ALL);
        addChip(R.id.chipChampions, "CHAMPIONS");
        addChip(R.id.chipPremier, "PREMIER");
        addChip(R.id.chipLaliga, "LALIGA");
        addChip(R.id.chipSerieA, "SERIEA");
        addChip(R.id.chipBundesliga, "BUNDESLIGA");
        addChip(R.id.chipLigue1, "LIGUE1");
        addChip(R.id.chipSudamerica, "SUDAMERICA");
        addChip(R.id.chipOtros, "OTROS");
        applyRealChipLogos();
    }

    /**
     * Los chips llevan el emblema REAL de cada competición (pack ESPN incluido
     * en {@code res/drawable-nodpi/}). Se asigna aquí y no en XML porque los
     * {@code drawableStart} de un TextView usan el tamaño intrínseco del PNG y
     * hay que escalarlo a 20 dp.
     */
    private void applyRealChipLogos() {
        setChipLogo(R.id.chipChampions, "Champions League");
        setChipLogo(R.id.chipPremier, "Premier League");
        setChipLogo(R.id.chipLaliga, "LaLiga");
        setChipLogo(R.id.chipSerieA, "Serie A");
        setChipLogo(R.id.chipBundesliga, "Bundesliga");
        setChipLogo(R.id.chipLigue1, "Ligue 1");
        setChipLogo(R.id.chipSudamerica, "Libertadores");
    }

    private void setChipLogo(int viewId, String leagueName) {
        TextView chip = findViewById(viewId);
        if (chip == null) return;
        android.graphics.drawable.Drawable logo =
                LeagueLogos.chipDrawable(this, LeagueLogos.res(leagueName), 20);
        if (logo != null) {
            chip.setCompoundDrawablesRelativeWithIntrinsicBounds(logo, null, null, null);
        }
    }

    private void addChip(int viewId, final String value) {
        TextView chip = findViewById(viewId);
        if (chip == null) return;
        leagueChips.add(chip);
        leagueChipValues.add(value);
        chip.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (value.equals(league)) return;
                league = value;
                updateChipSelection();
                recyclerView.scrollToPosition(0);
                refresh();
            }
        });
    }

    private void wireActions() {
        findViewById(R.id.btnRecargar).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { cargarPartidos(); }
        });
        findViewById(R.id.btnExportar).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, M3UExportActivity.class));
            }
        });
        findViewById(R.id.btnFuentes).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { mostrarConfiguracionFuentes(); }
        });
    }

    // ------------------------------------------------------------- data flow

    /** Carga la agenda en background y publica el resultado en el hilo UI. */
    private void cargarPartidos() {
        progressBar.setVisibility(View.VISIBLE);
        executor.execute(new Runnable() {
            @Override
            public void run() {
                final List<Match> matches;
                final List<LiveChannel> channels;
                try {
                    String[] sources = MatchStore.loadSources(MainActivity.this);
                    List<Match> scraped = (sources == null || sources.length == 0)
                            ? AgendaScraper.scrapeAll()
                            : AgendaScraper.scrapeAll(sources);
                    matches = scraped == null ? new ArrayList<Match>() : scraped;
                    if (!matches.isEmpty()) {
                        AgendaScraper.sortByLeague(matches);
                        MatchStore.save(MainActivity.this, matches);
                    }
                } catch (Exception e) {
                    ui.post(new Runnable() {
                        @Override public void run() {
                            progressBar.setVisibility(View.GONE);
                            Toast.makeText(MainActivity.this,
                                    R.string.sin_partidos, Toast.LENGTH_LONG).show();
                        }
                    });
                    return;
                }
                channels = loadDefaultChannels();

                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        progressBar.setVisibility(View.GONE);
                        if (channels != null && !channels.isEmpty()) {
                            applyChannels(channels);
                        }
                        if (matches.isEmpty()) {
                            List<Match> cached =
                                    AgendaScraper.filterCatalog(MatchStore.load(MainActivity.this));
                            if (!cached.isEmpty()) {
                                applyMatches(cached);
                                Toast.makeText(MainActivity.this,
                                        R.string.sin_conexion_cache, Toast.LENGTH_LONG).show();
                            } else {
                                refresh();
                                Toast.makeText(MainActivity.this,
                                        R.string.sin_partidos, Toast.LENGTH_LONG).show();
                            }
                            return;
                        }
                        applyMatches(matches);
                        Toast.makeText(MainActivity.this,
                                getString(R.string.partidos_cargados, matches.size()),
                                Toast.LENGTH_SHORT).show();
                    }
                });
            }
        });
    }

    private List<LiveChannel> loadDefaultChannels() {
        try {
            List<LiveChannel> list = AgendaScraper.getDefaultChannels();
            return list == null ? new ArrayList<LiveChannel>() : list;
        } catch (Exception e) {
            return new ArrayList<LiveChannel>();
        }
    }

    private void applyMatches(List<Match> matches) {
        allMatches.clear();
        if (matches != null) {
            allMatches.addAll(matches);
        }
        refresh();
    }

    private void applyChannels(List<LiveChannel> channels) {
        allChannels.clear();
        if (channels != null) {
            allChannels.addAll(channels);
        }
        if (mode == MODE_CHANNELS) {
            refresh();
        }
    }

    private void switchMode(int newMode) {
        if (mode == newMode) return;
        mode = newMode;
        updateTabSelection();
        recyclerView.scrollToPosition(0);
        refresh();
    }

    /** Reconstruye la lista visible, el contador y los estados vacíos. */
    private void refresh() {
        long now = System.currentTimeMillis();
        updateClock();
        updateTabSelection();
        updateChipSelection();
        updateLiveTabCount();

        // Los canales 24/7 no se filtran por liga: la fila de chips no aplica.
        leagueChipsRow.setVisibility(mode == MODE_CHANNELS ? View.GONE : View.VISIBLE);

        if (mode == MODE_CHANNELS) {
            currentMatches = new ArrayList<>();
            if (recyclerView.getAdapter() != channelAdapter) {
                recyclerView.setLayoutManager(channelLayoutManager);
                recyclerView.setAdapter(channelAdapter);
            }
            channelAdapter.submitList(allChannels);

            if (allChannels.isEmpty()) {
                showEmpty(getText(R.string.empty_channels));
            } else {
                hideEmpty();
                textStatusSummary.setText(getString(R.string.channels_count, allChannels.size()));
            }
            requestInitialFocus();
            return;
        }

        // Grid de 3 columnas: cards más anchas, nombres completos y legibles a 3 m.
        if (recyclerView.getAdapter() != matchAdapter) {
            recyclerView.setLayoutManager(layoutManager);
            recyclerView.setAdapter(matchAdapter);
        }

        List<Match> visible = new ArrayList<>();
        for (Match match : allMatches) {
            if (!CAT_ALL.equals(league)
                    && !league.equals(AgendaScraper.normalizeLeagueCategory(match.getLiga()))) {
                continue;
            }
            EcuTime.Info info = EcuTime.clasificar(match, now);
            if (mode == MODE_LIVE) {
                // "En Vivo" = se puede ver AHORA: en juego Y con proveedor.
                // Antes entraban los partidos de ESPN sin stream y la pestaña
                // se llenaba de cards que no abrían nada.
                if (info.estado != EcuTime.Estado.EN_VIVO) continue;
                if (!match.isPlayable()) continue;
            } else {
                int offset = EcuTime.dayOffsetEcu(match.getKickoffIso(), now);
                // 99 = sin fecha ISO válida: la agenda por defecto es la de hoy,
                // así que solo aparece en "Hoy" (nunca en Ayer/Mañana).
                if (offset == 99) {
                    if (mode != MODE_TODAY) continue;
                } else {
                    if (mode == MODE_TODAY && offset != 0) continue;
                    if (mode == MODE_TOMORROW && offset != 1) continue;
                    if (mode == MODE_YESTERDAY && offset != -1) continue;
                }
                // Calendario sin fuentes: solo se anuncia si AÚN NO EMPIEZA
                // ("Fuentes al iniciar", los espejos publican 15-30 min antes).
                // Un partido en juego o terminado sin stream no aporta nada:
                // era la avalancha de cards "Sin fuentes". En "Ayer" sí se
                // mantienen, porque esa pestaña es de resultados.
                if (!match.isPlayable() && mode != MODE_YESTERDAY
                        && info.estado != EcuTime.Estado.PROXIMO) {
                    continue;
                }
            }
            visible.add(match);
        }
        // Primero lo que se puede ver; dentro de cada grupo se respeta el
        // orden por estado/liga/hora que ya trae la agenda (sort estable).
        Collections.sort(visible, PLAYABLE_FIRST);

        currentMatches = visible;
        matchAdapter.submitList(visible);

        int liveCount = 0;
        for (Match match : allMatches) {
            if (!match.isPlayable()) continue;
            if (EcuTime.clasificar(match, now).estado == EcuTime.Estado.EN_VIVO) {
                liveCount++;
            }
        }
        textStatusSummary.setText(getString(R.string.status_summary, visible.size(), liveCount));

        if (visible.isEmpty()) {
            showEmpty(emptyMessageForMode());
        } else {
            hideEmpty();
        }
        requestInitialFocus();
    }

    // -------------------------------------------------------------- navegación

    @Override
    public void onMatchClick(Match match) {
        if (match != null) {
            launchPlayer(match);
        }
    }

    @Override
    public void onChannelClick(LiveChannel channel) {
        if (channel == null) return;
        Intent intent = new Intent(this, PlayerActivity.class);
        intent.putExtra("channel_slug", channel.slug);
        intent.putExtra("channel_provider_url", channel.providerUrl);
        intent.putExtra("match_title", channel.name);
        intent.putExtra("match_league", channel.category);
        startActivity(intent);
    }

    private void launchPlayer(Match match) {
        if (match == null) return;
        String url = match.getUrl() == null ? "" : match.getUrl().trim();
        if (url.isEmpty()) {
            String slug = match.getSlug() == null ? "" : match.getSlug().trim();
            if (!slug.isEmpty()) {
                url = "https://futbol-libre.app/match/" + slug;
            }
        }
        if (url.isEmpty() || !match.isPlayable()) {
            // Card del calendario (ESPN) sin proveedor: no abrimos un
            // reproductor vacío. Los espejos publican el enlace 15-30 min
            // antes del inicio, así que basta con refrescar.
            // (Literal: esta tarea no puede tocar res/values/strings.xml.)
            Toast.makeText(this, "Fuentes al iniciar · refresca en unos minutos",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        Intent intent = new Intent(this, PlayerActivity.class);
        intent.putExtra("match_url", url);
        intent.putExtra("match_title", match.getTitle());
        intent.putExtra("match_league", match.getLiga());
        intent.putExtra("match_kickoff", match.getKickoffIso());
        startActivity(intent);
    }

    // ------------------------------------------------------------------ estado

    private void updateClock() {
        if (textClockEcu != null) {
            textClockEcu.setText(EcuTime.ahoraEcu());
        }
    }

    private void updateLiveTabCount() {
        if (tabLive == null) return;
        long now = System.currentTimeMillis();
        int live = 0;
        for (Match match : allMatches) {
            // Solo cuenta lo que se puede ver: el badge "En Vivo (18)" con 15
            // partidos sin fuentes era la queja principal del QA.
            if (!match.isPlayable()) continue;
            if (EcuTime.clasificar(match, now).estado == EcuTime.Estado.EN_VIVO) {
                live++;
            }
        }
        tabLive.setText(live > 0
                ? getString(R.string.tab_live_count, live)
                : getString(R.string.tab_live));
    }

    private void updateTabSelection() {
        tabLive.setSelected(mode == MODE_LIVE);
        tabToday.setSelected(mode == MODE_TODAY);
        tabTomorrow.setSelected(mode == MODE_TOMORROW);
        tabYesterday.setSelected(mode == MODE_YESTERDAY);
        tabChannels.setSelected(mode == MODE_CHANNELS);
    }

    private void updateChipSelection() {
        for (int i = 0; i < leagueChips.size(); i++) {
            String value = leagueChipValues.get(i);
            TextView chip = leagueChips.get(i);
            boolean selected = value.equals(league);
            chip.setSelected(selected);
            if (CAT_ALL.equals(value)) {
                // "Todas" lleva el acento cian de marca cuando no está activo.
                chip.setTextColor(selected ? 0xFFF8FAFC : 0xFF00E5FF);
            }
        }
    }

    private int emptyTextForMode() {
        switch (mode) {
            case MODE_LIVE:
                return R.string.empty_live;
            case MODE_TOMORROW:
                return R.string.empty_tomorrow;
            case MODE_YESTERDAY:
                return R.string.empty_yesterday;
            case MODE_TODAY:
                return R.string.empty_today;
            default:
                return R.string.empty_generic;
        }
    }

    /**
     * Mensaje de estado vacío. Si hay una liga seleccionada, la culpa es del
     * chip y no de la disponibilidad: el texto lo dice (bug del QA §7.1, que
     * mostraba "No hay partidos en vivo" con "En Vivo (7)" en la cabecera).
     */
    private CharSequence emptyMessageForMode() {
        if (CAT_ALL.equals(league)) {
            return getText(emptyTextForMode());
        }
        return getString(R.string.empty_filtered_league, activeLeagueLabel());
    }

    /** Etiqueta visible del chip activo ("Bundesliga", "Sudamérica"…). */
    private String activeLeagueLabel() {
        for (int i = 0; i < leagueChips.size(); i++) {
            if (leagueChipValues.get(i).equals(league)) {
                CharSequence text = leagueChips.get(i).getText();
                if (text != null && text.length() > 0) {
                    return text.toString();
                }
            }
        }
        return league;
    }

    private void showEmpty(CharSequence message) {
        textEmpty.setText(message);
        textEmpty.setVisibility(View.VISIBLE);
    }

    private void hideEmpty() {
        textEmpty.setVisibility(View.GONE);
    }

    private void requestInitialFocus() {
        if (initialFocusDone) return;
        recyclerView.post(new Runnable() {
            @Override
            public void run() {
                if (initialFocusDone) return;
                // No robamos el foco si el usuario ya está navegando.
                if (getCurrentFocus() != null) return;
                if (recyclerView.getChildCount() > 0) {
                    initialFocusDone = true;
                    recyclerView.getChildAt(0).requestFocus();
                }
            }
        });
    }

    // ------------------------------------------------------- config de fuentes

    private void mostrarConfiguracionFuentes() {
        String[] sources = MatchStore.loadSources(this);
        if (sources == null || sources.length == 0) {
            sources = AgendaScraper.DEFAULT_SOURCES;
        }
        final EditText input = new EditText(this);
        input.setTextColor(0xFFF8FAFC);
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
                        new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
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
                            }
                        })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    // ------------------------------------------------------------- lifecycle

    @Override
    public void onLowMemory() {
        super.onLowMemory();
        // 1.5 GB de RAM: si el sistema aprieta, soltamos los escudos cacheados.
        if (crestCache != null) {
            crestCache.clear();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        ui.removeCallbacksAndMessages(null);
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
        if (crestCache != null) {
            crestCache.clear();
        }
    }
}
