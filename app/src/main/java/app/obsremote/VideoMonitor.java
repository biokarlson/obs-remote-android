package app.obsremote;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import java.util.Base64;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class VideoMonitor {
    private final ObsConnection obs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService decoder = Executors.newSingleThreadExecutor();
    private final Runnable nextFrame = this::requestFrame;
    private final ImageView image;
    private final TextView status;
    final FrameLayout view;
    private String scene = "";
    private boolean visible;
    private int generation;
    private long requestId;
    private boolean busy;

    VideoMonitor(MainActivity activity, ObsConnection obs, int frameColor) {
        this.obs = obs;
        view = new FrameLayout(activity) {
            @Override
            protected void onMeasure(int widthSpec, int heightSpec) {
                int width = MeasureSpec.getSize(widthSpec);
                int heightLimit = activity.dp(getResources().getConfiguration().screenHeightDp * 0.36f);
                super.onMeasure(widthSpec,
                        MeasureSpec.makeMeasureSpec(Math.min(width * 9 / 16, heightLimit),
                                MeasureSpec.EXACTLY));
            }
        };
        view.setBackground(activity.shape(activity.palette.background()));
        view.setClipToOutline(true);
        var border = activity.shape(Color.TRANSPARENT);
        border.setStroke(activity.dp(2), frameColor);
        view.setForeground(border);
        image = new ImageView(activity);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        view.addView(image, new FrameLayout.LayoutParams(-1, -1));
        status = activity.text("Ожидаем сцену OBS", 14, activity.palette.muted(), false);
        status.setGravity(Gravity.CENTER);
        view.addView(status, new FrameLayout.LayoutParams(-1, -1));
    }

    void update(String sceneName, boolean show) {
        if (scene.equals(sceneName) && visible == show) {
            return;
        }
        scene = sceneName;
        visible = show;
        generation++;
        image.setImageDrawable(null);
        image.setContentDescription(scene.isEmpty() ? null : "Кадр сцены " + scene);
        status.setText(scene.isEmpty() ? "Ожидаем сцену OBS" : "Получаем кадр…");
        status.setVisibility(TextView.VISIBLE);
        queue(0);
    }

    void resetConnection() {
        requestId++;
        busy = false;
        update("", false);
    }

    private void queue(long delayMs) {
        main.removeCallbacks(nextFrame);
        if (visible && !scene.isEmpty() && !busy) {
            main.postDelayed(nextFrame, delayMs);
        }
    }

    private void requestFrame() {
        busy = true;
        long id = ++requestId;
        int version = generation;
        obs.request("GetSourceScreenshot", ObsConnection.json("sourceName", scene,
                "imageFormat", "jpg", "imageWidth", 640, "imageHeight", 360,
                "imageCompressionQuality", 65), (data, error) -> {
            if (id != requestId || version != generation || error != null) {
                renderFrame(id, version, null);
                return;
            }
            String encoded = data.optString("imageData");
            decoder.execute(() -> {
                Bitmap bitmap = decode(encoded);
                main.post(() -> renderFrame(id, version, bitmap));
            });
        });
    }

    static Bitmap decode(String imageData) {
        int comma = imageData.indexOf(',');
        if (imageData.length() > 2_000_000) {
            return null;
        }
        try {
            byte[] bytes = Base64.getDecoder().decode(imageData.substring(comma + 1));
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
        } catch (IllegalArgumentException error) {
            return null;
        }
    }

    private void renderFrame(long id, int version, Bitmap bitmap) {
        if (id != requestId) {
            return;
        }
        busy = false;
        if (version != generation) {
            queue(0);
            return;
        }
        if (bitmap != null) {
            image.setImageBitmap(bitmap);
            status.setVisibility(TextView.GONE);
        } else {
            image.setImageDrawable(null);
            status.setText("Кадр недоступен. Повторяем…");
            status.setVisibility(TextView.VISIBLE);
        }
        queue(bitmap == null ? 2000 : 850);
    }

    void dispose() {
        resetConnection();
        main.removeCallbacksAndMessages(null);
        decoder.shutdownNow();
    }
}
