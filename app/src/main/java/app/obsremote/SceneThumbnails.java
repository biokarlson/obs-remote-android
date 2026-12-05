package app.obsremote;

import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class SceneThumbnails {
    private final ObsConnection obs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService decoder = Executors.newSingleThreadExecutor();
    private final Runnable next = this::requestVisible;
    private final Map<String, ImageView> tiles = new LinkedHashMap<>();
    private final Set<String> unavailable = new HashSet<>();
    private final LruCache<String, Bitmap> frames = new LruCache<>(32);
    private boolean visible;
    private boolean busy;
    private long epoch;

    SceneThumbnails(ObsConnection obs) {
        this.obs = obs;
    }

    void clearTiles() {
        tiles.clear();
    }

    void bind(String name, ImageView view) {
        tiles.put(name, view);
        Bitmap frame = frames.get(name);
        if (frame == null) {
            // setImageBitmap(null) leaves a drawable, which would skip the screenshot request.
            view.setImageDrawable(null);
        } else {
            view.setImageBitmap(frame);
        }
        view.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop,
                                        oldRight, oldBottom) -> schedule());
    }

    void setVisible(boolean show) {
        visible = show;
        if (show) {
            schedule();
        } else {
            main.removeCallbacks(next);
        }
    }

    void schedule() {
        if (visible && !busy) {
            main.removeCallbacks(next);
            main.postDelayed(next, 200);
        }
    }

    void invalidate(String name) {
        frames.remove(name);
        unavailable.remove(name);
        ImageView tile = tiles.get(name);
        if (tile != null) {
            tile.setImageDrawable(null);
            schedule();
        }
    }

    private void requestVisible() {
        Rect bounds = new Rect();
        for (Map.Entry<String, ImageView> tile : tiles.entrySet()) {
            String name = tile.getKey();
            if (tile.getValue().getDrawable() == null && !unavailable.contains(name)
                    && tile.getValue().isShown() && tile.getValue().getGlobalVisibleRect(bounds)) {
                request(name);
                return;
            }
        }
    }

    private void request(String name) {
        busy = true;
        long version = epoch;
        obs.request("GetSourceScreenshot", ObsConnection.json("sourceName", name,
                "imageFormat", "jpg", "imageWidth", 220, "imageHeight", 124,
                "imageCompressionQuality", 60), (data, error) -> {
            if (version != epoch) {
                return;
            }
            if (error != null) {
                finish(name, version, null);
                return;
            }
            String encoded = data.optString("imageData");
            decoder.execute(() -> {
                Bitmap image = VideoMonitor.decode(encoded);
                main.post(() -> finish(name, version, image));
            });
        });
    }

    private void finish(String name, long version, Bitmap frame) {
        if (version != epoch) {
            return;
        }
        busy = false;
        if (frame == null) {
            unavailable.add(name);
        } else {
            frames.put(name, frame);
            ImageView tile = tiles.get(name);
            if (tile != null) {
                tile.setImageBitmap(frame);
            }
        }
        schedule();
    }

    void reset() {
        epoch++;
        busy = false;
        frames.evictAll();
        unavailable.clear();
        setVisible(false);
    }

    void dispose() {
        reset();
        decoder.shutdownNow();
        main.removeCallbacksAndMessages(null);
    }
}
