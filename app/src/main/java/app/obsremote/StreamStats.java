package app.obsremote;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.Locale;


final class StreamStats {
    private static final long UPDATE_INTERVAL_MS = 1000;
    private static final String RECONNECTING = "OBS_WEBSOCKET_OUTPUT_RECONNECTING";
    private static final String STARTING = "OBS_WEBSOCKET_OUTPUT_STARTING";
    private static final String STOPPING = "OBS_WEBSOCKET_OUTPUT_STOPPING";

    final LinearLayout view;
    private final ObsConnection obs;
    private final AppPalette palette;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable update = this::poll;
    private final TextView state;
    private final TextView duration;
    private final TextView skipped;
    private final TextView rate;
    private final TextView cpu;
    private final TextView inline;
    private final LinearLayout stacked;
    private boolean running;
    private boolean statsPending;
    private boolean active;
    private int generation;
    private int eventRevision;
    private String transition = "";
    private long lastBytes = -1;
    private long lastSampleAt;
    private long lastDuration = -1;
    private double bitRate = Double.NaN;

    StreamStats(MainActivity activity, ObsConnection obs) {
        this.obs = obs;
        palette = activity.palette;
        view = activity.column();
        stacked = activity.column();
        state = activity.text("Эфир —", 11, palette.muted(), true);
        duration = activity.text("—:—:—", 12, palette.text(), true);
        skipped = activity.text("Пропуск —", 10, palette.muted(), false);
        rate = activity.text("— Мбит/с", 10, palette.muted(), false);
        cpu = activity.text("CPU — % · — FPS", 10, palette.muted(), false);
        activity.add(stacked, state, 0);
        activity.add(stacked, duration, 2);
        activity.add(stacked, skipped, 2);
        activity.add(stacked, rate, 2);
        activity.add(stacked, cpu, 2);
        activity.add(view, stacked, 0);
        inline = activity.text("", 10, palette.muted(), false);
        activity.add(view, inline, 0);
        setHorizontal(false);
    }

    void setHorizontal(boolean horizontal) {
        stacked.setVisibility(horizontal ? View.GONE : View.VISIBLE);
        inline.setVisibility(horizontal ? View.VISIBLE : View.GONE);
        renderInline();
    }

    void setRunning(boolean enabled) {
        if (running == enabled) {
            return;
        }
        running = enabled;
        generation++;
        statsPending = false;
        main.removeCallbacks(update);
        resetBitRate();
        renderRate();
        if (enabled) {
            main.post(update);
        }
    }

    void reset() {
        setRunning(false);
        active = false;
        transition = "";
        resetStreamValues();
        cpu.setText("CPU — % · — FPS");
        state.setText("Эфир —");
        state.setContentDescription(null);
        state.setTextColor(palette.muted());
        renderRate();
    }

    void onStreamEvent(JSONObject data) {
        eventRevision++;
        String outputState = data.optString("outputState");
        boolean nowActive = data.optBoolean("outputActive");
        if (active != nowActive || RECONNECTING.equals(outputState)
                || "OBS_WEBSOCKET_OUTPUT_RECONNECTED".equals(outputState)) {
            resetBitRate();
        }
        active = nowActive;
        transition = outputState;
        if (!active && !RECONNECTING.equals(transition)) {
            resetStreamValues();
        }
        renderState();
        renderRate();
    }

    private void poll() {
        int pollGeneration = generation;
        int streamRevision = eventRevision;
        obs.request("GetStreamStatus", null, (data, error) -> {
            if (!running || generation != pollGeneration) {
                return;
            }
            if (streamRevision == eventRevision) {
                if (error == null) {
                    updateStream(data);
                } else {
                    resetStreamValues();
                    state.setText("Статус неизвестен");
                    state.setContentDescription(null);
                    state.setTextColor(palette.muted());
                    renderRate();
                }
            }
            main.postDelayed(update, UPDATE_INTERVAL_MS);
        });
        if (running && generation == pollGeneration && !statsPending) {
            statsPending = true;
            obs.request("GetStats", null, (data, error) -> {
                if (!running || generation != pollGeneration) {
                    return;
                }
                statsPending = false;
                double fps = error == null ? data.optDouble("activeFps") : Double.NaN;
                double usage = error == null ? data.optDouble("cpuUsage") : Double.NaN;
                String cpuValue = Double.isFinite(usage)
                        ? String.format(Locale.getDefault(), "%.0f", usage) : "—";
                String frameRate = Double.isFinite(fps)
                        ? String.format(Locale.getDefault(), "%.0f", fps) : "—";
                cpu.setText("CPU " + cpuValue + " % · " + frameRate + " FPS");
                renderInline();
            });
        }
    }

    private void updateStream(JSONObject data) {
        active = data.optBoolean("outputActive");
        if (data.optBoolean("outputReconnecting")) {
            transition = RECONNECTING;
        } else if (!STARTING.equals(transition) && !STOPPING.equals(transition)) {
            transition = "";
        }
        if (active || RECONNECTING.equals(transition)) {
            long elapsed = data.optLong("outputDuration", -1);
            duration.setText(formatDuration(elapsed));
            long frames = data.optLong("outputSkippedFrames", -1);
            skipped.setText(frames >= 0 ? "Пропуск " + frames : "Пропуск —");
            if (RECONNECTING.equals(transition)) {
                resetBitRate();
            } else {
                measureBitRate(data.optLong("outputBytes", -1), elapsed);
            }
        } else {
            resetStreamValues();
        }
        renderState();
        renderRate();
    }

    private void measureBitRate(long bytes, long elapsed) {
        long now = SystemClock.elapsedRealtime();
        long interval = now - lastSampleAt;
        bitRate = lastBytes >= 0 && bytes >= lastBytes && elapsed >= lastDuration && interval > 0
                ? (bytes - lastBytes) * 0.008 / interval : Double.NaN;
        lastBytes = bytes;
        lastSampleAt = now;
        lastDuration = elapsed;
    }

    private static String formatDuration(long elapsed) {
        if (elapsed < 0) {
            return "—:—:—";
        }
        long seconds = elapsed / 1000;
        return String.format(Locale.getDefault(), "%02d:%02d:%02d",
                seconds / 3600, seconds / 60 % 60, seconds % 60);
    }

    private void resetBitRate() {
        lastBytes = -1;
        lastDuration = -1;
        bitRate = Double.NaN;
    }

    private void resetStreamValues() {
        resetBitRate();
        duration.setText("—:—:—");
        skipped.setText("Пропуск —");
    }

    private void renderState() {
        switch (transition) {
            case RECONNECTING:
                state.setText("↻ Переподкл.");
                state.setContentDescription("Эфир переподключается");
                state.setTextColor(palette.amber());
                break;
            case STARTING:
            case STOPPING:
                state.setText(STARTING.equals(transition) ? "Запуск эфира" : "Остановка");
                state.setContentDescription(null);
                state.setTextColor(palette.amber());
                break;
            default:
                state.setText(active ? "● Эфир" : "Нет эфира");
                state.setContentDescription(null);
                state.setTextColor(active ? palette.red() : palette.muted());
                break;
        }
    }

    private void renderRate() {
        String speed = Double.isFinite(bitRate)
                ? String.format(Locale.getDefault(), "%.1f", bitRate) : "—";
        rate.setText(speed + " Мбит/с");
        renderInline();
    }

    private void renderInline() {
        if (inline.getVisibility() == View.VISIBLE) {
            inline.setText(String.join(" · ", state.getText(), duration.getText(),
                    skipped.getText(), rate.getText(), cpu.getText()));
            inline.setTextColor(state.getCurrentTextColor());
        }
    }
}
