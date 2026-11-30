package tv.miptv.max;

import android.content.Intent;
import android.graphics.Rect;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.hls.HlsMediaSource;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.ui.PlayerView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import tv.miptv.max.core.scraper.StreamResolver;
import tv.miptv.max.ui.EcuTime;

/**
 * Reproductor HLS a pantalla completa pensado para el Fire TV Stick 4K (API 25, 1.5 GB).
 *
 * <p>Características:</p>
 * <ul>
 *   <li>OSD de TV con D-pad: título, liga/hora ECU, fuente activa y resolución.</li>
 *   <li>Selector de señal (píldoras) con todas las fuentes resueltas.</li>
 *   <li>Failover inteligente: siguiente fuente -> re-resolver una vez -> error con reintento.</li>
 *   <li>Buffer acotado (16 MB), sin caché de disco para HLS en vivo.</li>
 * </ul>
 */
@UnstableApi
public class PlayerActivity extends AppCompatActivity {

    private static final String TAG = "PlayerActivity";

    /** Auto-ocultado del OSD tras 5 s sin actividad en el D-pad. */
    private static final long OSD_TIMEOUT_MS = 5000L;

    /** Tope de memoria del buffer: seguro para un dispositivo de 1.5 GB de RAM. */
    private static final int TARGET_BUFFER_BYTES = 16 * 1024 * 1024;

    private static final int CONNECT_TIMEOUT_MS = 8000;
    private static final int READ_TIMEOUT_MS = 10000;

    private static final String DEFAULT_REFERER = "https://futbol-libre.app/";

    private static final String USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
            + "AppleWebKit/537.36 (KHTML, like Gecko) "
            + "Chrome/120.0.0.0 Safari/537.36";

    /** Verde del "punto" de fuente verificada. */
    private static final int COLOR_VERIFIED = 0xFF10B981;

    // ---------------------------------------------------------------- vistas

    private PlayerView playerView;
    private LinearLayout loadingOverlay;
    private ProgressBar progressPlayer;
    private TextView textPlayerStatus;
    private Button btnRetryStream;
    private ViewGroup osdContainer;
    private TextView textOsdTitle;
    private TextView textOsdSub;
    private TextView textOsdSource;
    private HorizontalScrollView chipsScroll;
    private LinearLayout sourceChipsContainer;
    private Button btnReloadStream;
    private Button btnNextSource;
    private Button btnExportarPlayer;

    // ---------------------------------------------------------------- estado

    private ExoPlayer player;
    private ExecutorService executor;
    private Handler handler;

    private List<StreamResolver.Result> streams;
    private final List<TextView> chipViews = new ArrayList<>();
    private int streamIndex = 0;

    private String matchUrl = "";
    private String matchTitle = "";
    private String matchLeague = "";
    private String matchKickoff = "";
    private String channelSlug = "";
    private String channelProviderUrl = "";

    private int videoWidth = 0;
    private int videoHeight = 0;

    private boolean osdVisible = false;
    private boolean retriedResolve = false;
    private boolean failoverScheduled = false;
    private boolean switching = false;
    private boolean userPaused = false;
    private boolean destroyed = false;

    private final Runnable hideOsdRunnable = new Runnable() {
        @Override
        public void run() {
            hideOsd();
        }
    };

    private final Runnable failoverRunnable = new Runnable() {
        @Override
        public void run() {
            failoverScheduled = false;
            doFailover();
        }
    };

    // ------------------------------------------------------------- lifecycle

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_player);
        applyImmersiveMode();
        setVolumeControlStream(AudioManager.STREAM_MUSIC);

        handler = new Handler(Looper.getMainLooper());

        playerView = findViewById(R.id.playerView);
        loadingOverlay = findViewById(R.id.loadingOverlay);
        progressPlayer = findViewById(R.id.progressPlayer);
        textPlayerStatus = findViewById(R.id.textPlayerStatus);
        btnRetryStream = findViewById(R.id.btnRetryStream);
        osdContainer = findViewById(R.id.osdContainer);
        textOsdTitle = findViewById(R.id.textOsdTitle);
        textOsdSub = findViewById(R.id.textOsdSub);
        textOsdSource = findViewById(R.id.textOsdSource);
        chipsScroll = findViewById(R.id.chipsScroll);
        sourceChipsContainer = findViewById(R.id.sourceChipsContainer);
        btnReloadStream = findViewById(R.id.btnReloadStream);
        btnNextSource = findViewById(R.id.btnNextSource);
        btnExportarPlayer = findViewById(R.id.btnExportarPlayer);

        Intent intent = getIntent();
        matchUrl = safe(intent.getStringExtra("match_url"));
        matchTitle = safe(intent.getStringExtra("match_title"));
        matchLeague = safe(intent.getStringExtra("match_league"));
        matchKickoff = safe(intent.getStringExtra("match_kickoff"));
        channelSlug = safe(intent.getStringExtra("channel_slug"));
        channelProviderUrl = safe(intent.getStringExtra("channel_provider_url"));

        executor = Executors.newSingleThreadExecutor();
        createPlayer();
        bindOsdHeader();
        wireListeners();
        resolveAndPlay();
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (player != null && !userPaused && player.getPlaybackState() != Player.STATE_IDLE) {
            player.setPlayWhenReady(true);
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (player != null) {
            player.setPlayWhenReady(false);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            applyImmersiveMode();
        }
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        if (handler != null) {
            handler.removeCallbacksAndMessages(null);
        }
        if (playerView != null) {
            playerView.setPlayer(null);
        }
        if (player != null) {
            player.release();
            player = null;
        }
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
        chipViews.clear();
        super.onDestroy();
    }

    // -------------------------------------------------------------- ventana

    /** Pantalla siempre encendida + fullscreen inmersivo (sin barras del sistema). */
    private void applyImmersiveMode() {
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    // ---------------------------------------------------------------- player

    private void createPlayer() {
        if (player != null) {
            return;
        }
        // Buffer corto y acotado: el Fire Stick de 1ª gen no debe acumular más de 16 MB.
        DefaultLoadControl loadControl = new DefaultLoadControl.Builder()
                .setBufferDurationsMs(15000, 30000, 2000, 4000)
                .setTargetBufferBytes(TARGET_BUFFER_BYTES)
                .setPrioritizeTimeOverSizeThresholds(true)
                .build();

        player = new ExoPlayer.Builder(this)
                .setLoadControl(loadControl)
                .build();

        player.addListener(new Player.Listener() {
            @Override
            public void onPlaybackStateChanged(int playbackState) {
                if (playbackState == Player.STATE_READY) {
                    hideLoadingOverlay();
                    updateOsdSourcePill();
                }
            }

            @Override
            public void onVideoSizeChanged(VideoSize videoSize) {
                videoWidth = videoSize.width;
                videoHeight = videoSize.height;
                updateOsdSourcePill();
            }

            @Override
            public void onPlayerError(PlaybackException error) {
                Log.w(TAG, "Fallo de reproducción (código " + error.errorCode
                        + "): " + error.getMessage());
                if (switching || failoverScheduled) {
                    return;
                }
                failoverScheduled = true;
                handler.removeCallbacks(failoverRunnable);
                handler.post(failoverRunnable);
            }
        });

        playerView.setPlayer(player);
    }

    private DataSource.Factory buildDataSourceFactory(String referer) {
        // El Referer se fija por fuente: cada CDN lo exige distinto (o no lo exige).
        return new DefaultHttpDataSource.Factory()
                .setUserAgent(USER_AGENT)
                .setConnectTimeoutMs(CONNECT_TIMEOUT_MS)
                .setReadTimeoutMs(READ_TIMEOUT_MS)
                .setAllowCrossProtocolRedirects(true)
                .setDefaultRequestProperties(
                        Collections.singletonMap("Referer", referer));
    }

    /**
     * Arranca la reproducción del elemento {@code index} de {@link #streams}.
     * Reutiliza la misma instancia de ExoPlayer (no se recrea en cada failover).
     */
    private void startPlayback(int index) {
        if (streams == null || streams.isEmpty()) {
            showFatalError(getString(R.string.sin_streams));
            return;
        }
        int target = index;
        if (target < 0) {
            target = 0;
        }
        if (target >= streams.size()) {
            target = streams.size() - 1;
        }
        streamIndex = target;

        StreamResolver.Result result = streams.get(target);
        if (result == null || !isPlayable(result.url)) {
            // Fuente inservible: se salta sin recursión para no encadenar llamadas.
            if (!failoverScheduled) {
                failoverScheduled = true;
                handler.post(failoverRunnable);
            }
            return;
        }

        if (player == null) {
            createPlayer();
        }
        videoWidth = 0;
        videoHeight = 0;

        String referer = isNotBlank(result.referer) ? result.referer : DEFAULT_REFERER;
        MediaSource mediaSource = new HlsMediaSource.Factory(buildDataSourceFactory(referer))
                .setAllowChunklessPreparation(true)
                .createMediaSource(MediaItem.fromUri(Uri.parse(result.url)));

        switching = true;
        try {
            player.stop();
            player.setMediaSource(mediaSource);
            player.prepare();
            player.setPlayWhenReady(true);
            userPaused = false;
        } catch (RuntimeException e) {
            Log.w(TAG, "No se pudo iniciar la señal " + (target + 1) + ": " + e.getMessage());
            switching = false;
            if (!failoverScheduled) {
                failoverScheduled = true;
                handler.post(failoverRunnable);
            }
            return;
        }
        switching = false;

        updateChips();
        updateOsdSourcePill();
    }

    /** Failover: siguiente fuente -> re-resolver una vez -> tarjeta de error con reintento. */
    private void doFailover() {
        if (destroyed || isFinishing()) {
            return;
        }
        if (streams != null) {
            int next = streamIndex + 1;
            while (next < streams.size() && !isPlayable(
                    streams.get(next) == null ? null : streams.get(next).url)) {
                next++;
            }
            if (next < streams.size()) {
                showStatus("Cambiando a " + labelOf(streams.get(next), next) + "…");
                startPlayback(next);
                return;
            }
        }
        if (!retriedResolve) {
            retriedResolve = true;
            failoverScheduled = false;
            showStatus("Buscando nuevas señales…");
            resolveAndPlay();
            return;
        }
        showFatalError("Ninguna señal está disponible ahora mismo. "
                + "Pulsa Reintentar en unos segundos.");
    }

    private void resolveAndPlay() {
        if (destroyed || executor == null || executor.isShutdown()) {
            return;
        }
        showStatus("Buscando señales…");
        executor.execute(new Runnable() {
            @Override
            public void run() {
                List<StreamResolver.Result> found = Collections.emptyList();
                boolean failed = false;
                try {
                    if (isNotBlank(matchUrl)) {
                        // Partido: todas las fuentes del evento (verificadas primero).
                        List<StreamResolver.Result> all =
                                StreamResolver.resolveAllForMatch(matchUrl);
                        if (all != null && !all.isEmpty()) {
                            found = all;
                        }
                        if (found.isEmpty()) {
                            List<StreamResolver.Result> fallback =
                                    StreamResolver.resolve(matchUrl);
                            if (fallback != null) {
                                found = fallback;
                            }
                        }
                        // Algunos orígenes envían además el slug del evento: último recurso.
                        if (found.isEmpty() && isNotBlank(channelSlug)) {
                            List<StreamResolver.Result> viaChannel =
                                    StreamResolver.resolveChannel(channelSlug, channelProviderUrl);
                            if (viaChannel != null) {
                                found = viaChannel;
                            }
                        }
                    } else if (isNotBlank(channelSlug)) {
                        // Canal 24/7.
                        List<StreamResolver.Result> viaChannel =
                                StreamResolver.resolveChannel(channelSlug, channelProviderUrl);
                        if (viaChannel != null) {
                            found = viaChannel;
                        }
                    }
                } catch (Exception e) {
                    failed = true;
                    Log.e(TAG, "Error resolviendo señales: " + e.getMessage());
                }
                onStreamsResolved(found, failed);
            }
        });
    }

    private void onStreamsResolved(final List<StreamResolver.Result> found,
                                   final boolean failed) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (destroyed || isFinishing()) {
                    return;
                }
                if (found == null || found.isEmpty()) {
                    showFatalError(failed
                            ? "No se pudo resolver la señal. Revisa la conexión."
                            : "No se encontraron señales para esta emisión.");
                    return;
                }
                streams = new ArrayList<>(found);
                streamIndex = 0;
                failoverScheduled = false;
                buildChips();
                showStatus("Conectando con " + labelOf(streams.get(0), 0) + "…");
                startPlayback(0);
            }
        });
    }

    // ------------------------------------------------------------------ OSD

    private void bindOsdHeader() {
        textOsdTitle.setText(isNotBlank(matchTitle)
                ? matchTitle
                : getString(R.string.app_name));

        StringBuilder sub = new StringBuilder();
        if (isNotBlank(matchLeague)) {
            sub.append(matchLeague);
        }
        if (isNotBlank(channelSlug) && !isNotBlank(matchUrl)) {
            if (sub.length() > 0) {
                sub.append("  ·  ");
            }
            sub.append("EN DIRECTO");
        }
        if (isNotBlank(matchKickoff)) {
            long kickoff = EcuTime.parseIso(matchKickoff);
            if (kickoff > 0) {
                if (sub.length() > 0) {
                    sub.append("  ·  ");
                }
                EcuTime.Info info = EcuTime.clasificar(matchKickoff, System.currentTimeMillis());
                if (info.estado == EcuTime.Estado.EN_VIVO) {
                    sub.append("\u25CF EN VIVO");
                } else {
                    sub.append(EcuTime.horaEcu(kickoff)).append(" ECU");
                }
            }
        }
        if (sub.length() == 0) {
            textOsdSub.setVisibility(View.GONE);
        } else {
            textOsdSub.setText(sub.toString());
        }
    }

    private void wireListeners() {
        btnExportarPlayer.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(PlayerActivity.this, M3UExportActivity.class));
            }
        });

        btnReloadStream.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                retriedResolve = false;
                failoverScheduled = false;
                resolveAndPlay();
            }
        });

        btnNextSource.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchSourceBy(1);
            }
        });

        btnRetryStream.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                retriedResolve = false;
                failoverScheduled = false;
                resolveAndPlay();
            }
        });
    }

    private void buildChips() {
        if (sourceChipsContainer == null) {
            return;
        }
        sourceChipsContainer.removeAllViews();
        chipViews.clear();
        if (streams == null || streams.isEmpty()) {
            return;
        }
        for (int i = 0; i < streams.size(); i++) {
            final int index = i;
            TextView chip = new TextView(this);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, dp(40));
            lp.setMarginEnd(dp(10));
            chip.setLayoutParams(lp);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(dp(18), 0, dp(18), 0);
            chip.setBackgroundResource(R.drawable.bg_source_chip);
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            chip.setTextColor(0xFFFFFFFF);
            chip.setSingleLine(true);
            chip.setEllipsize(TextUtils.TruncateAt.END);
            chip.setFocusable(true);
            chip.setClickable(true);
            chip.setText(buildChipText(i));
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    onChipClicked(index);
                }
            });
            chip.setOnFocusChangeListener(new View.OnFocusChangeListener() {
                @Override
                public void onFocusChange(View v, boolean hasFocus) {
                    if (hasFocus) {
                        scheduleOsdHide();
                    }
                }
            });
            sourceChipsContainer.addView(chip);
            chipViews.add(chip);
        }
        updateChips();
    }

    /** Texto de la píldora: "● " si está verificada, "✓" si es la que se está viendo. */
    private CharSequence buildChipText(int index) {
        if (streams == null || index < 0 || index >= streams.size()) {
            return "";
        }
        StreamResolver.Result result = streams.get(index);
        SpannableStringBuilder sb = new SpannableStringBuilder();
        if (result != null && result.verified) {
            sb.append("\u25CF ");
            sb.setSpan(new ForegroundColorSpan(COLOR_VERIFIED), 0, sb.length(),
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        sb.append(labelOf(result, index));
        if (index == streamIndex) {
            sb.append("  \u2713");
        }
        return sb;
    }

    private void updateChips() {
        for (int i = 0; i < chipViews.size(); i++) {
            TextView chip = chipViews.get(i);
            chip.setText(buildChipText(i));
            chip.setSelected(i == streamIndex);
        }
        if (osdVisible) {
            scrollActiveChipIntoView();
        }
    }

    private void updateOsdSourcePill() {
        if (textOsdSource == null) {
            return;
        }
        if (streams == null || streams.isEmpty()) {
            textOsdSource.setVisibility(View.GONE);
            return;
        }
        int index = streamIndex;
        if (index < 0) {
            index = 0;
        }
        if (index >= streams.size()) {
            index = streams.size() - 1;
        }
        StringBuilder sb = new StringBuilder(labelOf(streams.get(index), index));
        if (videoWidth > 0 && videoHeight > 0) {
            sb.append("  ·  ").append(videoWidth).append('x').append(videoHeight);
        }
        textOsdSource.setText(sb.toString());
        textOsdSource.setVisibility(View.VISIBLE);
    }

    private TextView activeChip() {
        if (chipViews.isEmpty()) {
            return null;
        }
        int index = streamIndex;
        if (index < 0) {
            index = 0;
        }
        if (index >= chipViews.size()) {
            index = chipViews.size() - 1;
        }
        return chipViews.get(index);
    }

    private void scrollActiveChipIntoView() {
        final TextView chip = activeChip();
        if (chip == null || chipsScroll == null) {
            return;
        }
        chipsScroll.post(new Runnable() {
            @Override
            public void run() {
                chip.requestRectangleOnScreen(
                        new Rect(0, 0, chip.getWidth(), chip.getHeight()), false);
            }
        });
    }

    private void showOsd() {
        if (osdContainer == null) {
            return;
        }
        osdContainer.setVisibility(View.VISIBLE);
        osdVisible = true;
        updateChips();
        focusActiveChip();
        scheduleOsdHide();
    }

    private void hideOsd() {
        if (handler != null) {
            handler.removeCallbacks(hideOsdRunnable);
        }
        if (osdContainer == null) {
            osdVisible = false;
            return;
        }
        // Se limpia el foco ANTES de ocultar: si no, el foco queda en una vista GONE.
        View focused = getCurrentFocus();
        if (focused != null && isInside(focused, osdContainer)) {
            focused.clearFocus();
        }
        osdContainer.setVisibility(View.GONE);
        osdVisible = false;
    }

    private void focusActiveChip() {
        TextView chip = activeChip();
        if (chip != null) {
            chip.requestFocus();
        } else if (btnReloadStream != null) {
            btnReloadStream.requestFocus();
        }
    }

    private void scheduleOsdHide() {
        if (handler == null) {
            return;
        }
        handler.removeCallbacks(hideOsdRunnable);
        handler.postDelayed(hideOsdRunnable, OSD_TIMEOUT_MS);
    }

    // ---------------------------------------------------------- estado en TV

    private void showStatus(String message) {
        if (loadingOverlay == null) {
            return;
        }
        loadingOverlay.setVisibility(View.VISIBLE);
        progressPlayer.setVisibility(View.VISIBLE);
        btnRetryStream.setVisibility(View.GONE);
        textPlayerStatus.setText(message);
    }

    private void hideLoadingOverlay() {
        if (loadingOverlay != null) {
            loadingOverlay.setVisibility(View.GONE);
        }
    }

    private void showFatalError(String message) {
        hideOsd();
        if (loadingOverlay == null) {
            return;
        }
        loadingOverlay.setVisibility(View.VISIBLE);
        progressPlayer.setVisibility(View.GONE);
        textPlayerStatus.setText(message);
        btnRetryStream.setVisibility(View.VISIBLE);
        btnRetryStream.requestFocus();
    }

    // -------------------------------------------------------------- acciones

    private void onChipClicked(int index) {
        if (streams == null || index < 0 || index >= streams.size()) {
            return;
        }
        if (index == streamIndex && player != null
                && player.getPlaybackState() != Player.STATE_IDLE) {
            togglePlayPause();
            return;
        }
        retriedResolve = false;
        failoverScheduled = false;
        showStatus("Cambiando a " + labelOf(streams.get(index), index) + "…");
        startPlayback(index);
    }

    /** Cambia de fuente con envolvente (última -> primera) para CH+/CH- y botones. */
    private void switchSourceBy(int delta) {
        if (streams == null || streams.isEmpty()) {
            showStatus("Aún no hay señales disponibles…");
            return;
        }
        int size = streams.size();
        int next = (streamIndex + delta) % size;
        if (next < 0) {
            next += size;
        }
        retriedResolve = false;
        failoverScheduled = false;
        showStatus("Cambiando a " + labelOf(streams.get(next), next) + "…");
        startPlayback(next);
    }

    private void togglePlayPause() {
        if (player == null) {
            return;
        }
        if (player.getPlaybackState() == Player.STATE_IDLE) {
            startPlayback(streamIndex);
            return;
        }
        if (player.isPlaying()) {
            userPaused = true;
            player.pause();
            showOsd();
        } else {
            userPaused = false;
            player.play();
            hideLoadingOverlay();
        }
    }

    // ---------------------------------------------------------------- teclas

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int keyCode = event.getKeyCode();
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            if (osdVisible && keyCode != KeyEvent.KEYCODE_BACK) {
                scheduleOsdHide();
            }
            if (handleTvKey(keyCode, event)) {
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    private boolean handleTvKey(int keyCode, KeyEvent event) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_BACK:
                if (osdVisible) {
                    hideOsd();
                } else {
                    finish();
                }
                return true;

            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_MENU:
                if (!osdVisible) {
                    showOsd();
                    return true;
                }
                // OSD visible: la navegación normal del D-pad mueve el foco.
                return false;

            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_PLAY:
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
                if (event.getRepeatCount() == 0) {
                    togglePlayPause();
                }
                return true;

            case KeyEvent.KEYCODE_CHANNEL_UP:
                if (event.getRepeatCount() == 0) {
                    switchSourceBy(1);
                }
                return true;

            case KeyEvent.KEYCODE_CHANNEL_DOWN:
                if (event.getRepeatCount() == 0) {
                    switchSourceBy(-1);
                }
                return true;

            default:
                return false;
        }
    }

    // --------------------------------------------------------------- helpers

    private String labelOf(StreamResolver.Result result, int index) {
        if (result != null && isNotBlank(result.label)) {
            return result.label.trim();
        }
        return "Señal " + (index + 1);
    }

    private static boolean isPlayable(String url) {
        return url != null && !url.trim().isEmpty();
    }

    private static boolean isNotBlank(String value) {
        return value != null && !value.trim().isEmpty();
    }

    private static String safe(String value) {
        return value == null ? "" : value.trim();
    }

    private int dp(int value) {
        return Math.round(getResources().getDisplayMetrics().density * value);
    }

    private static boolean isInside(View child, ViewGroup parent) {
        View current = child;
        while (current != null) {
            if (current == parent) {
                return true;
            }
            ViewParent viewParent = current.getParent();
            current = viewParent instanceof View ? (View) viewParent : null;
        }
        return false;
    }
}
