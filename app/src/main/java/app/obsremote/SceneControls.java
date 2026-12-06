package app.obsremote;

import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.LayerDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static app.obsremote.ObsConnection.json;

final class SceneControls {
    private static final float SOURCE_TEXT_SIZE = 12.8f;
    private static final int ZERO_DB_POSITION = 60;
    private static final int MAX_VOLUME_POSITION = 86;
    private static final double SILENT_DB = -100;
    private static final int VOLUME_STEPS_PER_DB = 10;
    private static final String MONITOR_OFF = "OBS_MONITORING_TYPE_NONE";
    private static final String MONITOR_ONLY = "OBS_MONITORING_TYPE_MONITOR_ONLY";
    private static final String MONITOR_AND_OUTPUT = "OBS_MONITORING_TYPE_MONITOR_AND_OUTPUT";

    private final MainActivity ui;
    private final ObsConnection obs;
    private final LinearLayout mixer;
    private final LinearLayout video;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable reload = this::refresh;
    private final Map<ItemKey, VideoRow> videos = new LinkedHashMap<>();
    private final Map<String, AudioRow> audios = new LinkedHashMap<>();
    private final Set<String> compactAudio = new HashSet<>();
    final SceneDrafts drafts = new SceneDrafts();
    private String scene = "";
    private boolean staging;
    private Load load;
    private AlertDialog monitorDialog;
    private long lastMeter;

    SceneControls(MainActivity ui, ObsConnection obs, LinearLayout mixer, LinearLayout video) {
        this.ui = ui;
        this.obs = obs;
        this.mixer = mixer;
        this.video = video;
        empty("Ожидаем сцену OBS");
    }

    void setScene(String name, boolean stageChanges) {
        if (!name.equals(scene) || staging != stageChanges) {
            scene = name;
            staging = stageChanges;
            refresh();
        }
    }

    private Object effective(SceneDrafts.Key key, Object value) {
        return staging ? drafts.value(scene, key, value) : value;
    }

    private void stage(SceneDrafts.Key key, Object original, Object next, JSONObject args) {
        drafts.put(scene, key, original, next, args);
        ui.onStudioDraftEdited();
    }

    void refreshSoon() {
        if (!scene.isEmpty()) {
            main.removeCallbacks(reload);
            main.postDelayed(reload, 160);
        }
    }

    private void refresh() {
        ui.clearPendingTap();
        if (monitorDialog != null) {
            monitorDialog.dismiss();
            monitorDialog = null;
        }
        main.removeCallbacksAndMessages(null);
        videos.clear();
        audios.clear();
        load = null;
        if (scene.isEmpty()) {
            empty("Ожидаем сцену OBS");
            return;
        }
        empty("Загружаем источники…");
        load = new Load(scene);
        load.readNext();
    }

    private void empty(String message) {
        mixer.removeAllViews();
        video.removeAllViews();
        ui.add(mixer, ui.text(message, 14, ui.palette.muted(), false), 0);
        ui.add(video, ui.text(message, 14, ui.palette.muted(), false), 0);
    }

    void onEvent(String type, JSONObject data) {
        switch (type) {
            case "SceneItemCreated":
            case "SceneItemRemoved":
            case "SceneItemListReindexed":
                if (load != null && load.containers.containsKey(data.optString("sceneName"))) {
                    refreshSoon();
                }
                break;
            case "SceneItemEnableStateChanged":
                VideoRow videoRow = videos.get(new ItemKey(data.optString("sceneName"),
                        data.optLong("sceneItemId", -1)));
                if (videoRow != null) {
                    ui.clearPendingTap(videoRow.toggle);
                    videoRow.revision++;
                    videoRow.enabled = data.optBoolean("sceneItemEnabled");
                    videoRow.render();
                }
                if (load != null && load.readingItems
                        && load.containers.containsKey(data.optString("sceneName"))) {
                    refreshSoon();
                }
                break;
            case "InputNameChanged":
                refreshSoon();
                break;
            case "InputMuteStateChanged":
            case "InputVolumeChanged":
            case "InputAudioMonitorTypeChanged":
                AudioRow audio = audios.get(data.optString("inputName"));
                if (audio != null) {
                    if (type.equals("InputVolumeChanged")) {
                        audio.volumeRevision++;
                        audio.db = data.optDouble("inputVolumeDb", audio.db);
                    } else if (type.equals("InputMuteStateChanged")) {
                        ui.clearPendingTap(audio.mute);
                        audio.muteRevision++;
                        audio.muted = data.optBoolean("inputMuted");
                    } else {
                        audio.monitorRevision++;
                        audio.monitorType = data.optString("monitorType", null);
                    }
                    audio.render();
                }
                break;
            case "InputVolumeMeters":
                meter(data.optJSONArray("inputs"));
                break;
            default:
                break;
        }
    }

    private void meter(JSONArray inputs) {
        long now = SystemClock.uptimeMillis();
        if (inputs == null || audios.isEmpty() || now - lastMeter < 80) {
            return;
        }
        lastMeter = now;
        for (AudioRow audio : audios.values()) {
            audio.peak = 0;
        }
        for (int i = 0; i < inputs.length(); i++) {
            JSONObject input = inputs.optJSONObject(i);
            if (input == null) {
                continue;
            }
            AudioRow audio = audios.get(input.optString("inputName"));
            JSONArray channels = input.optJSONArray("inputLevelsMul");
            if (audio == null || channels == null) {
                continue;
            }
            for (int channel = 0; channel < channels.length(); channel++) {
                JSONArray levels = channels.optJSONArray(channel);
                if (levels != null) {
                    audio.peak = Math.max(audio.peak, levels.optDouble(1, 0));
                }
            }
        }
        for (AudioRow audio : audios.values()) {
            double db = 20 * Math.log10(audio.peak);
            audio.meter.setProgress((int) Math.max(0, Math.min(60, db + 60)));
        }
    }

    private record ItemKey(String owner, long id) {}

    private record Container(String name, String path, boolean group) {}

    private final class Load {
        final Map<String, Container> containers = new HashMap<>();
        final ArrayDeque<Container> queue = new ArrayDeque<>();
        final Map<String, AudioRow> candidates = new LinkedHashMap<>();
        boolean readingItems = true;
        int remainingAudio;

        Load(String name) {
            enqueue(new Container(name, "", false));
        }

        void enqueue(Container container) {
            if (containers.putIfAbsent(container.name(), container) == null) {
                queue.addLast(container);
            }
        }

        void readNext() {
            Container owner = queue.pollFirst();
            if (owner == null) {
                readingItems = false;
                renderVideos();
                readAudio();
                return;
            }
            obs.request(owner.group() ? "GetGroupSceneItemList" : "GetSceneItemList",
                    json("sceneName", owner.name()), (data, error) -> {
                if (load != this) {
                    return;
                }
                if (error == null) {
                    readItems(owner, data.optJSONArray("sceneItems"));
                } else {
                    ui.showMessage(error);
                    if (owner.path().isEmpty()) {
                        empty("Не удалось загрузить источники");
                        return;
                    }
                }
                readNext();
            });
        }

        void readItems(Container owner, JSONArray items) {
            if (items == null) {
                return;
            }
            for (int i = items.length() - 1; i >= 0; i--) {
                JSONObject item = items.optJSONObject(i);
                if (item == null || !item.has("sceneItemId") || !item.has("sourceName")) {
                    continue;
                }
                String name = item.optString("sourceName");
                String label = owner.path().isEmpty() ? name : owner.path() + " / " + name;
                boolean group = item.optBoolean("isGroup");
                boolean nested = group || "OBS_SOURCE_TYPE_SCENE".equals(item.optString("sourceType"));
                String kind = item.optString("inputKind");
                if (!nested) {
                    candidates.computeIfAbsent(name, AudioRow::new);
                } else {
                    enqueue(new Container(name, label, group));
                }
                if (!audioOnly(kind)) {
                    ItemKey key = new ItemKey(owner.name(), item.optLong("sceneItemId"));
                    videos.put(key, new VideoRow(key, label, item.optBoolean("sceneItemEnabled")));
                }
            }
        }

        void readAudio() {
            remainingAudio = candidates.size();
            if (remainingAudio == 0) {
                renderAudio();
            }
            for (AudioRow audio : candidates.values()) {
                obs.request("GetInputVolume", json("inputName", audio.name), (data, error) -> {
                    if (load != this) {
                        return;
                    }
                    if (error != null) {
                        audioDone();
                        return;
                    }
                    audio.db = data.optDouble("inputVolumeDb", SILENT_DB);
                    audios.put(audio.name, audio);
                    audio.refreshMonitor();
                    int revision = audio.muteRevision;
                    obs.request("GetInputMute", json("inputName", audio.name), (mute, muteError) -> {
                        if (load != this) {
                            return;
                        }
                        if (muteError == null && audio.muteRevision == revision) {
                            audio.muted = mute.optBoolean("inputMuted");
                        }
                        audio.render();
                        audioDone();
                    });
                });
            }
        }

        void audioDone() {
            if (--remainingAudio == 0) {
                renderAudio();
            }
        }

        void renderAudio() {
            mixer.removeAllViews();
            for (AudioRow audio : candidates.values()) {
                if (audios.containsKey(audio.name)) {
                    if (mixer.getChildCount() > 0) {
                        View divider = new View(ui);
                        divider.setBackgroundColor(ui.palette.control());
                        var line = new LinearLayout.LayoutParams(-1, ui.dp(1));
                        line.setMargins(0, ui.dp(8), 0, ui.dp(8));
                        mixer.addView(divider, line);
                    }
                    ui.add(mixer, audio.view, 0);
                }
            }
            if (mixer.getChildCount() == 0) {
                ui.add(mixer, ui.text("В сцене нет источников звука", 14, ui.palette.muted(), false), 0);
            }
        }

        void renderVideos() {
            video.removeAllViews();
            for (VideoRow row : videos.values()) {
                ui.add(video, row.view, video.getChildCount() == 0 ? 0 : 4);
            }
            if (videos.isEmpty()) {
                ui.add(video, ui.text("В сцене нет источников видео", 14, ui.palette.muted(), false), 0);
            }
        }
    }

    // OBS WebSocket does not expose input output-flags for video.
    private static boolean audioOnly(String kind) {
        return kind.startsWith("wasapi_") || kind.startsWith("coreaudio_")
                || kind.startsWith("pulse_") || kind.startsWith("pipewire-audio")
                || kind.startsWith("linux-jack") || kind.startsWith("alsa_")
                || kind.equals("sck_audio_capture") || kind.equals("application_audio_capture");
    }

    private final class VideoRow {
        final ItemKey key;
        final SceneDrafts.Key editKey;
        final String label;
        final LinearLayout view = new LinearLayout(ui);
        final ImageButton toggle = ui.iconButton(R.drawable.ic_control_source_on, "");
        boolean enabled;
        boolean busy;
        int revision;

        VideoRow(ItemKey key, String label, boolean initiallyEnabled) {
            this.key = key;
            this.label = label;
            editKey = new SceneDrafts.Key("SetSceneItemEnabled", key.owner(), key.id());
            enabled = initiallyEnabled;
            view.setGravity(Gravity.CENTER_VERTICAL);
            view.setClipChildren(false);
            view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            TextView title = ui.text(label, SOURCE_TEXT_SIZE, ui.palette.text(), false);
            title.setPadding(0, 0, ui.dp(8), 0);
            view.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
            view.addView(toggle, ui.iconButtonSize());
            toggle.setImageTintList(null);
            view.setOnClickListener(row -> toggle.performClick());
            toggle.setOnClickListener(view -> {
                if (videos.get(key) == this && !busy && ui.canEditScene()) {
                    int version = revision;
                    ui.tapSceneControl(toggle, () -> toggleVisibility(version));
                }
            });
            render();
        }

        private void toggleVisibility(int version) {
            if (videos.get(key) != this || busy || version != revision || !ui.canEditScene()) {
                return;
            }
            boolean next = !displayedEnabled();
            JSONObject args = json("sceneName", key.owner(), "sceneItemId", key.id(),
                    "sceneItemEnabled", next);
            if (staging) {
                stage(editKey, enabled, next, args);
                render();
                return;
            }
            busy = true;
            toggle.setEnabled(false);
            obs.request("SetSceneItemEnabled", args, (data, error) -> {
                if (videos.get(key) != this) {
                    return;
                }
                busy = false;
                if (error == null && version == revision) {
                    enabled = next;
                } else if (error != null) {
                    ui.showMessage(error);
                    refreshSoon();
                }
                render();
            });
        }

        private boolean displayedEnabled() {
            return (Boolean) effective(editKey, enabled);
        }

        void render() {
            boolean visible = displayedEnabled();
            toggle.setImageResource(visible ? R.drawable.ic_control_source_on : R.drawable.ic_control_source_off);
            if (!visible && toggle.getDrawable().mutate() instanceof LayerDrawable offIcon) {
                offIcon.findDrawableByLayerId(R.id.source_monitor_outline).setTint(ui.palette.disabledMonitor());
            }
            ui.describeButton(toggle, (visible ? "Скрыть источник · " : "Показать источник · ") + label);
            toggle.setSelected(visible);
            toggle.setEnabled(!busy);
            ui.styleIconBackground(toggle, visible ? ui.palette.control() : ui.palette.redControl());
            toggle.setAlpha(busy ? 0.6f : 1f);
        }
    }

    private SeekBar volumeSlider() {
        Paint marker = new Paint(Paint.ANTI_ALIAS_FLAG);
        marker.setColor(ui.palette.muted());
        marker.setStrokeWidth(ui.dp(1));

        SeekBar slider = new SeekBar(ui) {
            @Override
            protected synchronized void onDraw(Canvas canvas) {
                super.onDraw(canvas);
                int trackWidth = getWidth() - getPaddingLeft() - getPaddingRight();
                float x = getPaddingLeft() + trackWidth * (float) ZERO_DB_POSITION / getMax();
                float trackY = (getHeight() + getPaddingTop() - getPaddingBottom()) / 2f;
                canvas.drawLine(x, trackY + ui.dp(5), x, trackY + ui.dp(9), marker);
            }
        };
        slider.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        slider.setMax(MAX_VOLUME_POSITION);
        return slider;
    }

    private final class AudioRow {
        final String name;
        final SceneDrafts.Key muteKey;
        final SceneDrafts.Key monitorKey;
        final SceneDrafts.Key volumeKey;
        final LinearLayout view = ui.column();
        final LinearLayout volume = new LinearLayout(ui);
        final TextView title;
        final SeekBar slider = volumeSlider();
        final Button quieter = ui.button("−");
        final Button louder = ui.button("+");
        final TextView value = ui.text("", SOURCE_TEXT_SIZE, ui.palette.muted(), true);
        final ProgressBar meter = new ProgressBar(ui, null, android.R.attr.progressBarStyleHorizontal);
        final ImageButton monitor = ui.iconButton(R.drawable.ic_control_headphones, "Прослушка");
        final ImageButton mute = ui.iconButton(R.drawable.ic_control_volume_on, "Выключить звук");
        final Runnable sendVolume = this::sendVolume;
        double db = SILENT_DB;
        double peak;
        Boolean muted;
        String monitorType;
        boolean dragging;
        boolean compact;
        boolean muteBusy;
        boolean monitorBusy;
        Double queuedVolumeDb;
        Double sentVolumeDb;
        int volumeRevision;
        int muteRevision;
        int monitorRevision;

        AudioRow(String name) {
            this.name = name;
            muteKey = new SceneDrafts.Key("SetInputMute", name, -1);
            monitorKey = new SceneDrafts.Key("SetInputAudioMonitorType", name, -1);
            volumeKey = new SceneDrafts.Key("SetInputVolume", name, -1);
            LinearLayout header = new LinearLayout(ui);
            header.setGravity(Gravity.CENTER_VERTICAL);
            header.setClipChildren(false);
            title = ui.text(name, SOURCE_TEXT_SIZE, ui.palette.text(), true);
            title.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            title.setMinHeight(ui.dp(48));
            title.setEllipsize(TextUtils.TruncateAt.END);
            title.setOnClickListener(clicked -> {
                if (audios.get(name) == this) {
                    ui.tapSceneControl(title, this::toggleCompact);
                }
            });
            header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
            meter.setMax(60);
            meter.setProgressTintList(ColorStateList.valueOf(ui.palette.accent()));
            meter.setProgressBackgroundTintList(ColorStateList.valueOf(ui.palette.control()));
            var meterSize = new LinearLayout.LayoutParams(ui.dp(54), ui.dp(6));
            meterSize.setMarginStart(ui.dp(8));
            header.addView(meter, meterSize);
            header.addView(monitor, ui.iconButtonSize());
            header.addView(mute, ui.iconButtonSize());
            ui.add(view, header, 0);

            volume.setGravity(Gravity.CENTER_VERTICAL);
            volume.setClipChildren(false);
            addVolumeButton(volume, quieter, "Уменьшить громкость", -1);
            slider.setContentDescription("Громкость · " + name);
            volume.addView(slider, new LinearLayout.LayoutParams(0, ui.dp(44), 1));
            addVolumeButton(volume, louder, "Увеличить громкость", 1);
            value.setMinWidth(ui.dp(53));
            value.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            volume.addView(value);
            ui.add(view, volume, 0);

            monitor.setOnClickListener(view -> {
                ui.clearPendingTap();
                toggleMonitor();
            });
            mute.setOnClickListener(view -> {
                if (audios.get(name) == this && mute.isEnabled() && ui.canEditScene()) {
                    int version = muteRevision;
                    ui.tapSceneControl(mute, () -> {
                        if (version == muteRevision) {
                            sendMute();
                        }
                    });
                }
            });
            slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onStartTrackingTouch(SeekBar bar) {
                    ui.clearPendingTap();
                    dragging = true;
                    main.removeCallbacks(sendVolume);
                    renderVolume();
                }

                @Override public void onStopTrackingTouch(SeekBar bar) {
                    dragging = false;
                    if (queuedVolumeDb != null) {
                        sendVolume();
                    } else {
                        renderVolume();
                    }
                }

                @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                    if (fromUser) {
                        queuedVolumeDb = progress == 0 ? SILENT_DB : progress - ZERO_DB_POSITION;
                        renderVolume();
                        if (!dragging) {
                            main.removeCallbacks(sendVolume);
                            main.postDelayed(sendVolume, 180);
                        }
                    }
                }
            });
            setCompact(compactAudio.contains(name));
            render();
        }

        private void toggleCompact() {
            if (audios.get(name) != this) {
                return;
            }
            if (compact) {
                compactAudio.remove(name);
            } else {
                compactAudio.add(name);
            }
            setCompact(!compact);
            render();
        }

        private void setCompact(boolean collapsed) {
            compact = collapsed;
            title.setMaxLines(compact ? 1 : 2);
            ui.describeButton(title, (compact ? "Развернуть канал · " : "Свернуть канал · ") + name);
            volume.setVisibility(compact ? View.GONE : View.VISIBLE);
            var meterSize = (LinearLayout.LayoutParams) meter.getLayoutParams();
            meterSize.width = ui.dp(compact ? 38 : 54);
            meterSize.height = ui.dp(compact ? 4 : 6);
            meter.setLayoutParams(meterSize);
        }

        private void addVolumeButton(LinearLayout row, Button button, String description, int direction) {
            button.setTextSize(14);
            ui.styleCompactButton(button);
            ui.describeButton(button, description + " · " + name);
            button.setOnClickListener(view -> stepVolume(direction));
            row.addView(button, ui.iconButtonSize());
        }

        private double displayedVolumeDb() {
            if (queuedVolumeDb != null) {
                return queuedVolumeDb;
            }
            if (sentVolumeDb != null) {
                return sentVolumeDb;
            }
            return (Double) effective(volumeKey, db);
        }

        private void stepVolume(int direction) {
            ui.clearPendingTap();
            if (audios.get(name) != this || dragging || !ui.canEditScene()) {
                return;
            }
            double current = displayedVolumeDb();
            double step = (Math.round(current * VOLUME_STEPS_PER_DB) + direction * ui.volumeStepTenths())
                    / (double) VOLUME_STEPS_PER_DB;
            double next = direction < 0 ? Math.max(SILENT_DB, step)
                    : current <= SILENT_DB ? 1 - ZERO_DB_POSITION
                    : Math.min(MAX_VOLUME_POSITION - ZERO_DB_POSITION, step);
            if (Double.compare(current, next) == 0) {
                return;
            }
            queuedVolumeDb = next;
            renderVolume();
            main.removeCallbacks(sendVolume);
            sendVolume();
        }

        private void renderVolume() {
            double displayedDb = displayedVolumeDb();
            if (!dragging) {
                slider.setProgress((int) Math.max(0,
                        Math.min(MAX_VOLUME_POSITION, Math.round(displayedDb + ZERO_DB_POSITION))));
            }
            showDb(displayedDb);
            slider.setEnabled(sentVolumeDb == null);
            quieter.setEnabled(!dragging && displayedDb > SILENT_DB);
            louder.setEnabled(!dragging && displayedDb < MAX_VOLUME_POSITION - ZERO_DB_POSITION);
            quieter.setAlpha(quieter.isEnabled() ? 1f : 0.76f);
            louder.setAlpha(louder.isEnabled() ? 1f : 0.76f);
        }

        void render() {
            renderVolume();
            Boolean displayedMute = (Boolean) effective(muteKey, muted);
            boolean silent = Boolean.TRUE.equals(displayedMute);
            mute.setEnabled(displayedMute != null && !muteBusy);
            mute.setSelected(silent);
            mute.setImageResource(silent ? R.drawable.ic_control_volume_off : R.drawable.ic_control_volume_on);
            ui.describeButton(mute, (displayedMute == null ? "Статус звука неизвестен"
                    : silent ? "Включить звук" : "Выключить звук") + " · " + name);
            int muteBackground = displayedMute == null ? ui.palette.control()
                    : silent ? ui.palette.redControl() : ui.palette.greenControl();
            ui.styleMixerIcon(mute, muteBackground, ui.palette.text(), compact);

            String displayedMonitor = (String) effective(monitorKey, monitorType);
            boolean listening = MONITOR_ONLY.equals(displayedMonitor)
                    || MONITOR_AND_OUTPUT.equals(displayedMonitor);
            monitor.setEnabled((listening || MONITOR_OFF.equals(displayedMonitor)) && !monitorBusy);
            monitor.setSelected(listening);
            ui.describeButton(monitor, (displayedMonitor == null ? "Статус прослушки неизвестен"
                    : listening ? "Отключить прослушку в OBS" : "Включить прослушку в OBS") + " · " + name);
            ui.styleMixerIcon(monitor, listening ? ui.palette.accent() : ui.palette.control(),
                    listening ? ui.palette.background() : ui.palette.text(), compact);
        }

        void showDb(double db) {
            value.setText(db <= SILENT_DB ? "−∞ дБ" : String.format(Locale.getDefault(), "%.1f дБ", db));
        }

        private void refreshMonitor() {
            int version = monitorRevision;
            obs.request("GetInputAudioMonitorType", json("inputName", name), (data, error) -> {
                if (audios.get(name) == this && monitorRevision == version && error == null) {
                    monitorType = data.optString("monitorType", null);
                    render();
                }
            });
        }

        private void toggleMonitor() {
            if (!ui.canEditScene()) {
                return;
            }
            String before = (String) effective(monitorKey, monitorType);
            if (MONITOR_ONLY.equals(before)) {
                monitorDialog = new AlertDialog.Builder(ui)
                        .setTitle("Отключить прослушку?")
                        .setMessage("Сейчас источник звучит только в мониторинге. При отключении прослушки OBS сможет выводить его звук в эфир и запись.")
                        .setNegativeButton("Отмена", null)
                        .setPositiveButton("Отключить", (dialog, which) -> sendMonitor(before, MONITOR_OFF))
                        .create();
                monitorDialog.setOnDismissListener(dialog -> {
                    if (monitorDialog == dialog) {
                        monitorDialog = null;
                    }
                });
                monitorDialog.show();
            } else if (MONITOR_AND_OUTPUT.equals(before) || MONITOR_OFF.equals(before)) {
                sendMonitor(before, MONITOR_OFF.equals(before) ? MONITOR_AND_OUTPUT : MONITOR_OFF);
            }
        }

        private void sendMonitor(String before, String next) {
            if (audios.get(name) != this || monitorBusy || !ui.canEditScene()
                    || !before.equals(effective(monitorKey, monitorType))) {
                return;
            }
            JSONObject args = json("inputName", name, "monitorType", next);
            if (staging) {
                stage(monitorKey, monitorType, next, args);
                render();
                return;
            }
            int version = monitorRevision;
            monitorBusy = true;
            render();
            obs.request("SetInputAudioMonitorType", args,
                    (data, error) -> {
                if (audios.get(name) != this) {
                    return;
                }
                monitorBusy = false;
                if (error == null && monitorRevision == version) {
                    monitorType = next;
                    monitorRevision++;
                } else if (error != null) {
                    ui.showMessage(error);
                    refreshMonitor();
                }
                render();
            });
        }

        private void sendMute() {
            Boolean displayedMute = (Boolean) effective(muteKey, muted);
            if (audios.get(name) != this || displayedMute == null || muteBusy || !ui.canEditScene()) {
                return;
            }
            boolean next = !displayedMute;
            JSONObject args = json("inputName", name, "inputMuted", next);
            if (staging) {
                stage(muteKey, muted, next, args);
                render();
                return;
            }
            int version = muteRevision;
            muteBusy = true;
            render();
            obs.request("SetInputMute", args, (data, error) -> {
                if (audios.get(name) != this) {
                    return;
                }
                muteBusy = false;
                if (error == null && muteRevision == version) {
                    muted = next;
                } else if (error != null) {
                    ui.showMessage(error);
                }
                render();
            });
        }

        private void sendVolume() {
            if (audios.get(name) != this || sentVolumeDb != null || queuedVolumeDb == null || dragging) {
                return;
            }
            double target = queuedVolumeDb;
            queuedVolumeDb = null;
            JSONObject args = target <= SILENT_DB ? json("inputName", name, "inputVolumeMul", 0)
                    : json("inputName", name, "inputVolumeDb", target);
            if (!ui.canEditScene()) {
                renderVolume();
                return;
            }
            if (staging) {
                stage(volumeKey, db, target, args);
                renderVolume();
                return;
            }
            int version = volumeRevision;
            sentVolumeDb = target;
            renderVolume();
            obs.request("SetInputVolume", args, (data, error) -> {
                if (audios.get(name) != this) {
                    return;
                }
                sentVolumeDb = null;
                if (error == null && volumeRevision == version) {
                    db = target;
                } else if (error != null) {
                    ui.showMessage(error);
                }
                renderVolume();
                sendVolume();
            });
        }
    }
}
