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

import com.google.android.exoplayer2.MediaItem;
import com.google.android.exoplayer2.database.StandaloneDatabaseProvider;
import com.google.android.exoplayer2.source.MediaSource;
import com.google.android.exoplayer2.source.hls.HlsMediaSource;
import com.google.android.exoplayer2.ui.PlayerView;
import com.google.android.exoplayer2.upstream.DefaultHttpDataSource;
import com.google.android.exoplayer2.upstream.cache.CacheDataSource;
import com.google.android.exoplayer2.upstream.cache.LeastRecentlyUsedCacheEvictor;
import com.google.android.exoplayer2.upstream.cache.SimpleCache;
import com.google.android.exoplayer2.ExoPlayer;

import java.io.File;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import tv.miptv.max.core.model.Match;
import tv.miptv.max.core.scraper.StreamResolver;

/** Full-screen HLS player for a selected match. */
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
        String title = getIntent().getStringExtra("match_title");
        if (title == null) title = getString(R.string.app_name);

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
                } catch (Exception e) {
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

        com.google.android.exoplayer2.upstream.DataSource.Factory upstream =
                dataSourceFactory;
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
