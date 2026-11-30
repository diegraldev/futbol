package tv.miptv.max;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Button;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.media3.common.MediaItem;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.database.StandaloneDatabaseProvider;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.cache.CacheDataSource;
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor;
import androidx.media3.datasource.cache.SimpleCache;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.hls.HlsMediaSource;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.ui.PlayerView;

import java.io.File;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import tv.miptv.max.core.scraper.StreamResolver;

/** Full-screen HLS player for a selected match. */
@UnstableApi
public class PlayerActivity extends AppCompatActivity {

    private static final String TAG = "PlayerActivity";

    private PlayerView playerView;
    private ExoPlayer player;
    private SimpleCache cache;
    private ExecutorService executor;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_player);

        playerView = findViewById(R.id.playerView);
        Button btnExportar = findViewById(R.id.btnExportarPlayer);

        String matchUrl = getIntent().getStringExtra("match_url");

        executor = Executors.newSingleThreadExecutor();
        File cacheDir = new File(getCacheDir(), "miptv-media");
        if (!cacheDir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            cacheDir.mkdirs();
        }
        try {
            cache = new SimpleCache(cacheDir,
                    new LeastRecentlyUsedCacheEvictor(64L * 1024L * 1024L),
                    new StandaloneDatabaseProvider(this));
        } catch (Exception e) {
            Log.w(TAG, "No se pudo crear la caché de media: " + e.getMessage());
            cache = null;
        }

        btnExportar.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(PlayerActivity.this, M3UExportActivity.class));
            }
        });

        resolveAndPlay(matchUrl);
    }

    private void resolveAndPlay(final String matchUrl) {
        executor.execute(new Runnable() {
            @Override
            public void run() {
                final List<StreamResolver.Result> streams;
                try {
                    streams = (matchUrl != null && !matchUrl.isEmpty())
                            ? StreamResolver.resolve(matchUrl)
                            : Collections.<StreamResolver.Result>emptyList();
                } catch (final Exception e) {
                    Log.e(TAG, "Error resolviendo stream: " + e.getMessage());
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            Toast.makeText(PlayerActivity.this,
                                    R.string.error_resolver, Toast.LENGTH_LONG).show();
                        }
                    });
                    return;
                }

                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (streams == null || streams.isEmpty()) {
                            Toast.makeText(PlayerActivity.this,
                                    R.string.sin_streams, Toast.LENGTH_LONG).show();
                            return;
                        }
                        startPlayback(streams.get(0));
                    }
                });
            }
        });
    }

    private void startPlayback(StreamResolver.Result result) {
        String referer = result.referer;
        if (referer == null || referer.isEmpty()) {
            referer = "https://pelotalibres.net/";
        }

        DefaultHttpDataSource.Factory dataSourceFactory = new DefaultHttpDataSource.Factory()
                .setUserAgent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
                        + "AppleWebKit/537.36 (KHTML, like Gecko) "
                        + "Chrome/120.0.0.0 Safari/537.36")
                .setDefaultRequestProperties(
                        Collections.<String, String>singletonMap("Referer", referer))
                .setAllowCrossProtocolRedirects(true);

        DataSource.Factory upstream = dataSourceFactory;
        if (cache != null) {
            upstream = new CacheDataSource.Factory()
                    .setCache(cache)
                    .setUpstreamDataSourceFactory(dataSourceFactory)
                    .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR);
        }

        MediaSource mediaSource = new HlsMediaSource.Factory(upstream)
                .setAllowChunklessPreparation(true)
                .createMediaSource(MediaItem.fromUri(Uri.parse(result.url)));

        player = new ExoPlayer.Builder(this).build();
        playerView.setPlayer(player);
        player.setMediaSource(mediaSource);
        player.prepare();
        player.setPlayWhenReady(true);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            finish();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (player != null) {
            player.setPlayWhenReady(false);
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (player != null) {
            player.release();
            player = null;
        }
        if (playerView != null) {
            playerView.setPlayer(null);
        }
        if (cache != null) {
            try {
                cache.release();
            } catch (Exception ignored) {
            }
            cache = null;
        }
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
    }
}
