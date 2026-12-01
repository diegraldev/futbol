package tv.miptv.max;

import android.content.Intent;
import android.graphics.Rect;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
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
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.hls.HlsDataSourceFactory;
import androidx.media3.exoplayer.hls.HlsMediaSource;
import androidx.media3.exoplayer.hls.playlist.DefaultHlsPlaylistTracker;
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParserFactory;
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistTracker;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.upstream.CmcdConfiguration;
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy;
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy;
import androidx.media3.ui.PlayerView;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
 *   <li>Directo realmente continuo: objetivo de 6 s desde el borde del directo,
 *       cabeceras anti-caché y watchdog que devuelve el vídeo al borde en vivo
 *       (ver {@link #checkLiveHealth()}).</li>
 *   <li>Failover inteligente: recuperar la misma fuente -> siguiente fuente ->
 *       re-resolver una vez -> error con reintento.</li>
 *   <li>Buffer acotado (16 MB), sin caché de disco para HLS en vivo.</li>
 * </ul>
 *
 * <p><b>Por qué el directo se paraba (1-dic-2026):</b> los manifiestos de los
 * espejos ({@code 2.ftlly.com}, {@code 93.domhsd.com}, ...) son media playlists
 * en vivo con solo 4 segmentos de ~5,6 s (ventana de ~22 s) y purgan los
 * segmentos en cuanto salen de la ventana. Media3 arranca por defecto a
 * {@code 3 x targetDuration} = 18 s del borde en vivo, o sea a 4 s del final de
 * la ventana: al pedir el siguiente segmento ya había sido borrado (404,
 * {@code HlsMediaChunk.loadMedia}) o el tracker declaraba el manifiesto
 * atascado ({@code PlaylistStuckException}, error 2000). El vídeo se quedaba
 * congelado en el último fragmento y la app saltaba a otra fuente 404.</p>
 */
@UnstableApi
public class PlayerActivity extends AppCompatActivity {

    private static final String TAG = "PlayerActivity";

    /** Auto-ocultado del OSD tras 5 s sin actividad en el D-pad. */
    private static final long OSD_TIMEOUT_MS = 5000L;

    /** Tope de memoria del buffer: seguro para un dispositivo de 1.5 GB de RAM. */
    private static final int TARGET_BUFFER_BYTES = 16 * 1024 * 1024;

    private static final int CONNECT_TIMEOUT_MS = 8000;
    private static final int READ_TIMEOUT_MS = 12000;

    /**
     * Distancia al borde del directo con la que arrancamos y reconectamos.
     *
     * <p>La ventana en vivo de estos espejos es de ~22 s (4 segmentos de 5,6 s) y
     * cada segmento se purga a los ~19 s. 7 s deja dos segmentos de buffer por
     * delante y margen de sobra antes de que el más viejo desaparezca.</p>
     */
    private static final long LIVE_TARGET_OFFSET_MS = 7000L;

    /**
     * Multiplicador del "playlist atascado" de Media3 (por defecto 3,5).
     *
     * <p>Con target duration 6 s el valor por defecto lanza
     * {@code PlaylistStuckException} a los 21 s sin cambios en el manifiesto: en
     * estos CDN (que responden desde caché de borde) es demasiado agresivo y
     * mataba la reproducción. 10,0 da 60 s de margen; el watchdog recupera mucho
     * antes si de verdad se corta.</p>
     */
    private static final double PLAYLIST_STUCK_COEFFICIENT = 10.0d;

    /**
     * Reintentos silenciosos por carga (chunk / manifiesto). El CDN responde a
     * veces 404 o 5xx de forma transitoria mientras mueve la ventana en vivo;
     * agotar el turno y lanzar {@code onPlayerError} rompía el directo (pantalla
     * negra + "Reconectando"). Con reintentos rápidos el fallo se absorbe sin
     * que el usuario vea nada.
     */
    private static final int SILENT_LOAD_RETRIES = 10;

    /** Cada cuánto revisa el watchdog el estado del directo. */
    private static final long WATCHDOG_INTERVAL_MS = 2000L;

    /**
     * Único criterio de corte: {@code STATE_BUFFERING} continuo durante 20 s.
     * La posición del reproductor NO se usa (en directo es relativa a la ventana
     * deslizante y no sirve como señal de progreso).
     */
    private static final long BUFFERING_STALL_MS = 20000L;

    /** Reconexiones seguidas al mismo espejo antes de pasar a la siguiente fuente. */
    private static final int MAX_LIVE_RECOVERIES = 3;

    /**
     * Si el mismo fallo se repite antes de este tiempo, el espejo no sirve y se
     * cambia limpiamente al siguiente en vez de insistir.
     */
    private static final long MIRROR_GIVE_UP_MS = 15000L;

    /** Reproducción continua necesaria para considerar la señal sana otra vez. */
    private static final long HEALTHY_PLAYBACK_MS = 10000L;

    private static final String USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
            + "AppleWebKit/537.36 (KHTML, like Gecko) "
            + "Chrome/120.0.0.0 Safari/537.36";

    /** Verde del "punto" de fuente verificada. */
    private static final int COLOR_VERIFIED = 0xFF10B981;

    /**
     * Tracker HLS con el umbral de "playlist atascado" relajado. Se reutiliza la
     * misma fábrica para todas las fuentes (no guarda estado entre ellas).
     */
    private static final HlsPlaylistTracker.Factory LIVE_PLAYLIST_TRACKER_FACTORY =
            new HlsPlaylistTracker.Factory() {
                @Override
                public HlsPlaylistTracker createTracker(
                        HlsDataSourceFactory dataSourceFactory,
                        LoadErrorHandlingPolicy loadErrorHandlingPolicy,
                        HlsPlaylistParserFactory playlistParserFactory,
                        @Nullable CmcdConfiguration cmcdConfiguration) {
                    return new DefaultHlsPlaylistTracker(
                            dataSourceFactory,
                            loadErrorHandlingPolicy,
                            playlistParserFactory,
                            cmcdConfiguration,
                            PLAYLIST_STUCK_COEFFICIENT);
                }
            };

    /**
     * Política de errores pensada para un directo que NUNCA debe cortarse.
     *
     * <p>Con {@code DefaultLoadErrorHandlingPolicy(1)} un 404/5xx/IO transitorio
     * del CDN agotaba los reintentos en milisegundos, ExoPlayer lanzaba
     * {@code onPlayerError} y la app rehacía la fuente: pantalla negra y aviso
     * "Reconectando…" entre fragmentos. Aquí esos fallos se reintentan en
     * silencio (500 ms – 1 s) tantas veces como haga falta; el manifiesto en vivo
     * se refresca mientras tanto y la reproducción continúa sin enterarse.</p>
     */
    @UnstableApi
    private static final class SilentLoadErrorPolicy extends DefaultLoadErrorHandlingPolicy {

        SilentLoadErrorPolicy() {
            super(SILENT_LOAD_RETRIES);
        }

        @Override
        public long getRetryDelayMsFor(LoadErrorInfo loadErrorInfo) {
            IOException error = loadErrorInfo.exception;
            int attempt = loadErrorInfo.errorCount;

            if (error instanceof HttpDataSource.InvalidResponseCodeException) {
                int code = ((HttpDataSource.InvalidResponseCodeException) error).responseCode;
                if (code == 404 || code == 410) {
                    // Segmento purgado de la ventana: dos intentos cortos y, si
                    // sigue sin estar, que suba el error para recolocarnos en el
                    // borde (recuperación suave, sin cortar la imagen).
                    return attempt <= 2 ? 500L : C.TIME_UNSET;
                }
                if (code == 408 || code == 429 || code >= 500) {
                    // Cortes transitorios del CDN: reintento rápido y silencioso.
                    return Math.min(1000L, 500L * attempt);
                }
                return C.TIME_UNSET;
            }

            if (error instanceof HttpDataSource.HttpDataSourceException
                    || error instanceof IOException) {
                // Timeout, conexión reiniciada, manifiesto a medio escribir...
                return Math.min(1000L, 400L + 300L * attempt);
            }
            return C.TIME_UNSET;
        }

        @Override
        public int getMinimumLoadableRetryCount(int dataType) {
            return SILENT_LOAD_RETRIES;
        }
    }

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
    private TextView textOsdLive;
    private TextView textOsdLiveOffset;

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

    // ------------------------------------------------- watchdog del directo

    /** Reconexiones seguidas al mismo espejo (se reinicia al reproducir bien). */
    private int liveRecoveries = 0;

    /** Marca de la última recolocación silenciosa. */
    private long lastRecoveryAtMs = 0L;
    private long playStartedAtMs = 0L;
    private long bufferingSinceMs = 0L;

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

    private final Runnable watchdogRunnable = new Runnable() {
        @Override
        public void run() {
            if (destroyed) {
                return;
            }
            try {
                checkLiveHealth();
            } catch (RuntimeException e) {
                Log.w(TAG, "Watchdog: " + e.getMessage());
            }
            if (!destroyed && handler != null) {
                handler.postDelayed(this, WATCHDOG_INTERVAL_MS);
            }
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
        textOsdLive = findViewById(R.id.textOsdLive);
        textOsdLiveOffset = findViewById(R.id.textOsdLiveOffset);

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
        startWatchdog();
    }

    @Override
    protected void onStop() {
        super.onStop();
        stopWatchdog();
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
        stopWatchdog();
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
        // Buffer corto y acotado: el Fire Stick de 1ª gen no debe acumular más de
        // 16 MB. La ventana en vivo de estos CDN es de ~22 s (y cada segmento se
        // borra a los ~19 s), así que pedir 30 s de buffer (configuración
        // anterior) era contraproducente: el reproductor nunca llegaba a su
        // objetivo y acababa pidiendo segmentos ya purgados. Con 5 s de mínimo y
        // 12 s de máximo se llena casi todo el margen que da el directo.
        // Buffer ajustado a la ventana real (~22 s = 4 x 5,6 s) con el que Media3
        // se encarga solo: 6 s de mínimo, 15 s de máximo, sin acumular memoria en
        // un equipo de 1,5 GB ni salir nunca de la ventana en vivo.
        DefaultLoadControl loadControl = new DefaultLoadControl.Builder()
                .setBufferDurationsMs(6000, 15000, 1500, 2500)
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
                    updateLiveUi();
                } else if (playbackState == Player.STATE_ENDED) {
                    // Un directo NUNCA termina: si el manifiesto se cierra es que
                    // el espejo se quedó sin segmentos. Hay que volver al borde.
                    if (!switching) {
                        recoverLive("fin de playlist en directo");
                    }
                }
            }

            @Override
            public void onIsPlayingChanged(boolean isPlaying) {
                updateLiveUi();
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
                if (switching) {
                    return;
                }
                // Fuera de la ventana en vivo, o un 404/5xx transitorio del
                // fragmento: UN intento silencioso de volver al borde. Si el
                // mismo fallo se repite enseguida, se cambia de espejo.
                recoverLive("error " + error.errorCode);
            }
        });

        playerView.setKeepContentOnPlayerReset(true);
        playerView.setPlayer(player);
    }

    /**
     * Cabeceras de red del HLS. El manifiesto en vivo se pide cada pocos
     * segundos: si el CDN (o cualquier caché intermedia) devuelve una copia
     * vieja, Media3 acaba lanzando {@code PlaylistStuckException}. Se fuerza
     * revalidación y se envía el {@code Origin} que esperan los espejos.
     */
    private DataSource.Factory buildDataSourceFactory(String referer) {
        Map<String, String> headers = new HashMap<String, String>();
        if (isNotBlank(referer)) {
            headers.put("Referer", referer);
            String origin = originOf(referer);
            if (isNotBlank(origin)) {
                headers.put("Origin", origin);
            }
        }
        headers.put("Accept",
                "application/vnd.apple.mpegurl, application/x-mpegURL, video/mp2t, */*");
        headers.put("Cache-Control", "no-cache, no-store, max-age=0");
        headers.put("Pragma", "no-cache");

        return new DefaultHttpDataSource.Factory()
                .setUserAgent(USER_AGENT)
                .setConnectTimeoutMs(CONNECT_TIMEOUT_MS)
                .setReadTimeoutMs(READ_TIMEOUT_MS)
                .setAllowCrossProtocolRedirects(true)
                .setDefaultRequestProperties(headers);
    }

    /** {@code https://host:443/x/y?z} -> {@code https://host:443}. */
    private static String originOf(String url) {
        if (url == null) {
            return "";
        }
        Uri uri = Uri.parse(url.trim());
        String scheme = uri.getScheme();
        String authority = uri.getAuthority();
        if (scheme == null || authority == null) {
            return "";
        }
        return scheme + "://" + authority;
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
        // Cambio de fuente (usuario o failover): contadores a cero.
        liveRecoveries = 0;
        lastRecoveryAtMs = 0L;
        prepareCurrentSource();
    }

    /**
     * (Re)prepara la fuente actual desde el borde del directo, con un tracker
     * nuevo. Lo usan tanto el arranque como la autorrecuperación del directo.
     */
    private void prepareCurrentSource() {
        if (streams == null || streamIndex < 0 || streamIndex >= streams.size()) {
            showFatalError(getString(R.string.sin_streams));
            return;
        }
        StreamResolver.Result result = streams.get(streamIndex);
        if (result == null || !isPlayable(result.url)) {
            // Fuente inservible: se salta sin recursión para no encadenar llamadas.
            scheduleFailover();
            return;
        }

        if (player == null) {
            createPlayer();
        }
        videoWidth = 0;
        videoHeight = 0;
        resetStallTracking();
        lastRecoveryAtMs = SystemClock.elapsedRealtime();

        String referer = isNotBlank(result.referer) ? result.referer : "";
        if (!isNotBlank(referer)) {
            referer = originOf(result.url) + "/";
        }

        MediaSource mediaSource = new HlsMediaSource.Factory(buildDataSourceFactory(referer))
                .setAllowChunklessPreparation(true)
                .setPlaylistTrackerFactory(LIVE_PLAYLIST_TRACKER_FACTORY)
                // Reintentos rápidos y silenciosos: un 404/5xx transitorio del
                // CDN ya no rompe el directo ni pinta "Reconectando…".
                .setLoadErrorHandlingPolicy(new SilentLoadErrorPolicy())
                .createMediaSource(buildMediaItem(result.url));

        switching = true;
        try {
            player.stop();
            // resetPosition = true: cada arranque/reconexión empieza en el
            // borde del directo, nunca en una posición antigua ya purgada.
            player.setMediaSource(mediaSource, true);
            player.prepare();
            player.setPlayWhenReady(true);
            userPaused = false;
        } catch (RuntimeException e) {
            Log.w(TAG, "No se pudo iniciar la señal " + (streamIndex + 1) + ": " + e.getMessage());
            switching = false;
            scheduleFailover();
            return;
        }
        switching = false;

        updateChips();
        updateOsdSourcePill();
        updateLiveUi();
    }

    /** Elemento de Media3 con configuración de directo conservadora (API 25). */
    private MediaItem buildMediaItem(String url) {
        MediaItem.LiveConfiguration liveConfiguration =
                new MediaItem.LiveConfiguration.Builder()
                        .setTargetOffsetMs(LIVE_TARGET_OFFSET_MS)
                        // Sin acelerón/frenado del vídeo: en API 25 provoca
                        // glitches de audio. El borde se mantiene con seeks.
                        .setMinPlaybackSpeed(1f)
                        .setMaxPlaybackSpeed(1f)
                        .build();
        return new MediaItem.Builder()
                .setUri(Uri.parse(url))
                .setLiveConfiguration(liveConfiguration)
                .build();
    }

    private void scheduleFailover() {
        if (failoverScheduled) {
            return;
        }
        failoverScheduled = true;
        handler.removeCallbacks(failoverRunnable);
        handler.post(failoverRunnable);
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

    // ------------------------------------------------ watchdog del directo

    private void startWatchdog() {
        if (handler == null) {
            return;
        }
        handler.removeCallbacks(watchdogRunnable);
        handler.postDelayed(watchdogRunnable, WATCHDOG_INTERVAL_MS);
    }

    private void stopWatchdog() {
        if (handler != null) {
            handler.removeCallbacks(watchdogRunnable);
        }
    }

    /**
     * Vigila el directo con una única señal fiable: si el reproductor se queda en
     * {@code STATE_BUFFERING} más de {@link #BUFFERING_STALL_MS} seguidos.
     *
     * <p><b>Ojo:</b> aquí NO se mira {@code getCurrentPosition()}. En un HLS en
     * directo esa posición es relativa a la ventana deslizante del manifiesto
     * ({@code windowStartTimeMs}), así que al avanzar la ventana se queda casi
     * quieta —o incluso retrocede— aunque el vídeo vaya perfecto. Un watchdog
     * basado en ella daba el directo por congelado cada segundo y reiniciaba una
     * reproducción sana: ese era el origen del congelamiento entre fragmentos.
     * Mientras {@code player.isPlaying()} sea verdadero, aquí no se toca nada.</p>
     */
    private void checkLiveHealth() {
        if (player == null || streams == null || streams.isEmpty() || switching) {
            return;
        }
        int playbackState = player.getPlaybackState();
        if (playbackState == Player.STATE_IDLE) {
            return;
        }
        long now = SystemClock.elapsedRealtime();

        if (userPaused || !player.getPlayWhenReady()) {
            bufferingSinceMs = 0L;
            return;
        }

        // Vídeo avanzando: nunca se interrumpe. Solo se anota que la señal está
        // sana para perdonar reconexiones anteriores.
        if (playbackState == Player.STATE_READY && player.isPlaying()) {
            bufferingSinceMs = 0L;
            if (playStartedAtMs == 0L) {
                playStartedAtMs = now;
            } else if (now - playStartedAtMs >= HEALTHY_PLAYBACK_MS) {
                liveRecoveries = 0;
            }
            updateLiveUi();
            return;
        }

        playStartedAtMs = 0L;
        if (playbackState == Player.STATE_BUFFERING) {
            if (bufferingSinceMs == 0L) {
                bufferingSinceMs = now;
            } else if (now - bufferingSinceMs >= BUFFERING_STALL_MS) {
                bufferingSinceMs = 0L;
                onLiveStallDetected();
                return;
            }
        } else {
            bufferingSinceMs = 0L;
        }
        updateLiveUi();
    }

    /**
     * Buffer atascado de verdad (20 s sin imagen). Se recoloca en el borde una
     * vez, en silencio; si vuelve a pasar enseguida, se cambia de espejo.
     */
    private void onLiveStallDetected() {
        if (destroyed || isFinishing() || switching) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        boolean recentRecovery = lastRecoveryAtMs != 0L
                && now - lastRecoveryAtMs < MIRROR_GIVE_UP_MS;
        if (recentRecovery || liveRecoveries >= MAX_LIVE_RECOVERIES) {
            Log.w(TAG, "Buffer atascado otra vez; cambiando de espejo.");
            liveRecoveries = 0;
            lastRecoveryAtMs = 0L;
            doFailover();
            return;
        }
        liveRecoveries++;
        Log.w(TAG, "Buffer atascado " + BUFFERING_STALL_MS + " ms; recolocando en el borde ("
                + liveRecoveries + "/" + MAX_LIVE_RECOVERIES + ")");
        seekToLiveEdgeAndResume();
    }

    /**
     * Vuelve al borde del directo <b>en silencio</b>: seek al inicio por defecto
     * (que en directo es el borde) y prepare sobre la misma fuente. La superficie
     * conserva el último fotograma ({@code keepContentOnPlayerReset}) y no se
     * pinta ningún aviso, así que no hay pantalla negra ni "Reconectando…".
     */
    private void seekToLiveEdgeAndResume() {
        if (destroyed || isFinishing() || player == null || switching) {
            return;
        }
        lastRecoveryAtMs = SystemClock.elapsedRealtime();
        bufferingSinceMs = 0L;
        try {
            player.seekToDefaultPosition();
            player.prepare();
            player.setPlayWhenReady(true);
        } catch (RuntimeException e) {
            Log.w(TAG, "No se pudo volver al borde del directo: " + e.getMessage());
            doFailover();
        }
    }

    /**
     * Respuesta a un error de reproducción en directo: <b>un solo</b> intento
     * silencioso de volver al borde. Si el mismo error se repite dentro de
     * {@link #MIRROR_GIVE_UP_MS}, el espejo no sirve y se cambia limpiamente al
     * siguiente.
     */
    private void recoverLive(String reason) {
        if (destroyed || isFinishing() || switching) {
            return;
        }
        if (streams == null || streams.isEmpty()) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        boolean repeated = lastRecoveryAtMs != 0L && now - lastRecoveryAtMs < MIRROR_GIVE_UP_MS;
        if (repeated) {
            Log.w(TAG, "Fallo repetido (" + reason + "); cambiando de espejo.");
            liveRecoveries = 0;
            lastRecoveryAtMs = 0L;
            doFailover();
            return;
        }
        liveRecoveries++;
        Log.w(TAG, "Recuperación silenciosa (" + reason + "): volviendo al borde del directo.");
        seekToLiveEdgeAndResume();
    }

    private void resetStallTracking() {
        playStartedAtMs = 0L;
        bufferingSinceMs = 0L;
    }

    // ------------------------------------------------------ estado en directo

    /**
     * Pinta el estado de directo. Nunca hay barra de progreso tipo VOD: estos
     * flujos no tienen duración, así que el usuario ve "● EN DIRECTO" y cuánto
     * va por detrás del borde en vivo.
     *
     * <p>La insignia de directo vive <b>sólo</b> dentro del OSD auto-ocultable:
     * cuando el OSD se oculta, el vídeo queda totalmente limpio, sin ninguna
     * píldora flotante encima.</p>
     */
    private void updateLiveUi() {
        boolean active = player != null
                && (player.getPlaybackState() == Player.STATE_READY
                || player.getPlaybackState() == Player.STATE_BUFFERING);

        long liveOffset = C.TIME_UNSET;
        if (player != null && player.isCurrentMediaItemLive()) {
            liveOffset = player.getCurrentLiveOffset();
        }
        String offsetText = "";
        if (liveOffset != C.TIME_UNSET && liveOffset >= 0) {
            long seconds = Math.round(liveOffset / 1000.0);
            if (seconds <= 1) {
                offsetText = "en el borde del directo";
            } else {
                offsetText = "−" + seconds + " s del directo";
            }
        }
        if (textOsdLive != null) {
            textOsdLive.setVisibility(active ? View.VISIBLE : View.GONE);
            textOsdLive.setText("\u25CF EN DIRECTO");
        }
        if (textOsdLiveOffset != null) {
            textOsdLiveOffset.setVisibility(active ? View.VISIBLE : View.GONE);
            textOsdLiveOffset.setText(offsetText);
        }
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
                reloadCurrentSource();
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
                liveRecoveries = 0;
                lastRecoveryAtMs = 0L;
                resolveAndPlay();
            }
        });
    }

    /** Recargar: vuelve al borde del directo sin salir de la app. */
    private void reloadCurrentSource() {
        failoverScheduled = false;
        liveRecoveries = 0;
        lastRecoveryAtMs = 0L;
        resetStallTracking();
        if (streams != null && !streams.isEmpty()) {
            showStatus("Reconectando el directo…");
            prepareCurrentSource();
        } else {
            retriedResolve = false;
            resolveAndPlay();
        }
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
        updateLiveUi();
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
        updateLiveUi();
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
            resetStallTracking();
            // Volver al borde del directo al reanudar: la posición en pausa
            // puede haber quedado fuera de la ventana en vivo.
            player.seekToDefaultPosition();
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
