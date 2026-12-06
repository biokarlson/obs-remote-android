package app.obsremote;

import android.animation.AnimatorInflater;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.accessibility.AccessibilityManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import androidx.core.graphics.ColorUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

import okhttp3.HttpUrl;

public final class MainActivity extends Activity implements ObsConnection.Listener {
    private static final int SCAN_OBS_QR = 100;
    private static final int ICON_TOUCH_SIZE = 48;
    private static final float ICON_BUTTON_SIZE = 43.2f;
    private static final int PREVIEW_FRAME = 0xFF185D36;
    private static final int PROGRAM_FRAME = 0xFF7D1D24;
    private static final long[] RECONNECT_DELAYS_MS = {1000, 2000, 4000};
    private static final String DOUBLE_TAP_SCENES = "doubleTapScenes";
    private static final String VOLUME_STEP = "volumeStep";
    private static final int[] VOLUME_STEP_TENTHS = {1, 5, 10};
    private static final int DEFAULT_VOLUME_STEP_INDEX = 1;
    private static final String LIGHT_THEME = "lightTheme";
    private static final Uri PROJECT_URL = Uri.parse("https://github.com/biokarlson/obs-remote-android");

    private record SettingsState(String host, String port, String password, boolean secure,
                                 int scrollY, ConnectionProfiles.Profile target,
                                 boolean targetRemembered, boolean reconnect) {}

    AppPalette palette;
    private SettingsState settingsBeforeThemeChange;
    private final List<String> scenes = new ArrayList<>();
    private final Handler connectionHandler = new Handler(Looper.getMainLooper());
    private final Runnable retryConnection = () -> startConnection(this.automaticAttempt);
    private final Runnable clearPendingTap = this::clearPendingTap;
    private ObsConnection obs;
    private ConnectionProfiles profiles;
    private ConnectionProfiles.Profile target;
    private VideoMonitor monitor;
    private VideoMonitor previewMonitor;
    private StreamStats streamStats;
    private SceneControls sourceControls;
    private SceneThumbnails thumbnails;
    private boolean connecting;
    private boolean connected;
    private boolean foreground;
    private boolean resumeConnection = true;
    private boolean automaticAttempt;
    private boolean targetRemembered;
    private boolean retryScheduled;
    private int retryCount;
    private boolean settingsOpen;
    private boolean collectionChanging;
    private boolean sceneBusy;
    private boolean doubleTapControls;
    private int volumeStepIndex;
    private View pendingTapTarget;
    private Drawable pendingTapForeground;
    private long firstTapAt;
    private String currentScene = "";
    private String previewScene = "";
    private String studioTapScene = "";
    private long studioTapAt;
    private Boolean studioMode;
    private boolean studioModeBusy;
    private boolean studioLayout;
    private int studioRevision;
    private int previewRevision;
    private boolean scenesLoaded;
    private boolean sceneListRefreshing;
    private boolean sceneListDirty;
    private int sceneRevision;
    private int collectionRevision;
    private AlertDialog stopDialog;
    private AlertDialog outputDialog;
    private AlertDialog sceneConfirmDialog;

    private ScrollView scroll;
    private EditText host;
    private EditText port;
    private EditText password;
    private Switch secure;
    private TextView title;
    private View connectionDot;
    private TextView message;
    private Button connectionButton;
    private ImageButton navigation;
    private Button qrButton;
    private ImageButton outputsButton;
    private ImageButton studioButton;
    private LinearLayout outputs;
    private LinearLayout settings;
    private LinearLayout history;
    private LinearLayout dashboard;
    private LinearLayout monitorRow;
    private LinearLayout monitorArea;
    private LinearLayout previewPanel;
    private LinearLayout programPanel;
    private TextView programLabel;
    private TextView draftLabel;
    private LinearLayout sceneGrid;
    private Output stream;
    private Output recording;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        var preferences = getPreferences(MODE_PRIVATE);
        boolean light = preferences.getBoolean(LIGHT_THEME, false);
        setTheme(light ? R.style.AppThemeLight : R.style.AppTheme);
        super.onCreate(savedInstanceState);
        palette = AppPalette.create(this, light);
        obs = new ObsConnection(this);
        profiles = new ConnectionProfiles(preferences);
        doubleTapControls = preferences.getBoolean(DOUBLE_TAP_SCENES, true);
        int savedVolumeStep = preferences.getInt(VOLUME_STEP, DEFAULT_VOLUME_STEP_INDEX);
        volumeStepIndex = savedVolumeStep >= 0 && savedVolumeStep < VOLUME_STEP_TENTHS.length
                ? savedVolumeStep : DEFAULT_VOLUME_STEP_INDEX;

        LinearLayout screen = column();
        screen.setBackground(screenBackground());
        screen.setFocusableInTouchMode(true);
        screen.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets safe = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()
                                | WindowInsets.Type.ime());
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            } else {
                view.setPadding(0, insets.getSystemWindowInsetTop(),
                        0, insets.getSystemWindowInsetBottom());
            }
            return insets;
        });
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
        }
        setContentView(screen);
        if (light) {
            if (Build.VERSION.SDK_INT >= 30) {
                var insets = getWindow().getInsetsController();
                if (insets != null) {
                    int appearance = android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                    insets.setSystemBarsAppearance(appearance, appearance);
                }
            } else {
                View decor = getWindow().getDecorView();
                decor.setSystemUiVisibility(decor.getSystemUiVisibility() | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
            }
        }

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setClipChildren(false);
        header.setClipToPadding(false);
        header.setPadding(dp(16), dp(6), dp(12), dp(8));
        connectionDot = new View(this);
        GradientDrawable dot = shape(palette.accent());
        dot.setShape(GradientDrawable.OVAL);
        connectionDot.setBackground(dot);
        connectionDot.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        var dotSize = new LinearLayout.LayoutParams(dp(9), dp(9));
        dotSize.setMarginEnd(dp(8));
        header.addView(connectionDot, dotSize);
        title = text("OBS Remote", 28, palette.appearance().heading(), true);
        title.setLetterSpacing(-0.035f);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.setClipChildren(false);
        actions.setClipToPadding(false);
        actions.setBackground(cardBackground());
        actions.setElevation(dp(4));
        actions.setPadding(dp(2), 0, dp(2), 0);
        header.addView(actions);
        navigation = iconButton(R.drawable.ic_control_settings, "Настройки");
        navigation.setOnClickListener(view -> setPage(!settingsOpen));
        actions.addView(navigation, iconButtonSize());
        outputsButton = iconButton(R.drawable.ic_control_broadcast, "Эфир и запись");
        outputsButton.setOnClickListener(view -> showOutputs());
        LinearLayout.LayoutParams outputIcon = iconButtonSize();
        outputIcon.setMarginStart(dp(1));
        actions.addView(outputsButton, outputIcon);
        studioButton = iconButton(R.drawable.ic_control_studio, "Режим студии");
        studioButton.setOnClickListener(view -> toggleStudioMode());
        var studioIcon = iconButtonSize();
        studioIcon.setMarginStart(dp(1));
        actions.addView(studioButton, studioIcon);
        add(screen, header, 0);

        message = text("", 14, palette.red(), false);
        message.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        message.setVisibility(View.GONE);
        message.setPadding(dp(12), 0, dp(12), dp(6));
        add(screen, message, 0);

        monitor = new VideoMonitor(this, obs, PROGRAM_FRAME);
        previewMonitor = new VideoMonitor(this, obs, PREVIEW_FRAME);
        streamStats = new StreamStats(this, obs);
        monitorArea = card();
        monitorArea.setPadding(dp(8), dp(8), dp(8), dp(8));
        monitorRow = new LinearLayout(this);
        monitorRow.setGravity(Gravity.CENTER_VERTICAL);
        previewPanel = column();
        add(previewPanel, text("Предпросмотр", 11, palette.accent(), true), 0);
        add(previewPanel, previewMonitor.view, 3);
        previewPanel.setVisibility(View.GONE);
        var previewSize = new LinearLayout.LayoutParams(0, -2, 1);
        previewSize.setMarginEnd(dp(8));
        monitorRow.addView(previewPanel, previewSize);
        programPanel = column();
        programLabel = text("Эфир", 11, Color.RED, true);
        programLabel.setVisibility(View.GONE);
        add(programPanel, programLabel, 0);
        add(programPanel, monitor.view, 0);
        monitorRow.addView(programPanel, new LinearLayout.LayoutParams(0, -2, 2));
        LinearLayout.LayoutParams statsSize = new LinearLayout.LayoutParams(0, -2, 1);
        statsSize.setMarginStart(dp(8));
        monitorRow.addView(streamStats.view, statsSize);
        LinearLayout.LayoutParams monitorSize = new LinearLayout.LayoutParams(-1, -2);
        monitorSize.setMargins(dp(12), 0, dp(12), dp(6));
        add(monitorArea, monitorRow, 0);
        screen.addView(monitorArea, monitorSize);

        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        screen.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout content = column();
        content.setPadding(dp(12), dp(4), dp(12), dp(12));
        scroll.addView(content);

        dashboard = column();
        add(content, dashboard, 0);
        thumbnails = new SceneThumbnails(obs);
        scroll.setOnScrollChangeListener((view, x, y, oldX, oldY) -> {
            clearPendingTap();
            thumbnails.schedule();
        });
        LinearLayout scenesCard = dashboardCard(0);
        scenesCard.setClipChildren(false);
        sceneGrid = column();
        sceneGrid.setClipChildren(false);
        add(scenesCard, sceneGrid, 0);
        draftLabel = text("Дважды нажмите сцену для эфира", 12, palette.muted(), false);
        draftLabel.setGravity(Gravity.CENTER_HORIZONTAL);
        draftLabel.setVisibility(View.GONE);
        add(scenesCard, draftLabel, 4);
        LinearLayout mixer = dashboardControls("Микшер");
        LinearLayout video = dashboardControls("Источники");
        sourceControls = new SceneControls(this, obs, mixer, video);

        settings = column();
        add(content, settings, 0);
        LinearLayout connection = card();
        add(settings, connection, 0);
        add(connection, text("Подключение к OBS", 20, palette.appearance().heading(), true), 0);
        qrButton = button("Сканировать QR OBS");
        styleButton(qrButton, palette.control(), palette.text());
        qrButton.setOnClickListener(view -> scanQr());
        add(connection, qrButton, 12);

        host = field("IP-адрес или имя компьютера", InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_URI);
        add(connection, host, 16);
        port = field("Порт", InputType.TYPE_CLASS_NUMBER);
        port.setText("4455");
        port.setContentDescription("Порт WebSocket");
        add(connection, port, 8);
        password = field("Пароль WebSocket", InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        password.setSaveEnabled(false);
        password.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        password.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        add(connection, password, 8);
        secure = new Switch(this);
        secure.setText("Защищённый WebSocket (TLS)");
        secure.setTextSize(14);
        secure.setMinHeight(dp(48));
        add(connection, secure, 4);

        connectionButton = button("Подключиться");
        connectionButton.setOnClickListener(view -> toggleConnection());
        add(connection, connectionButton, 14);

        addTapSettings();
        LinearLayout mixerSettings = section(settings, "Шаг громкости", 16);
        addChoices(mixerSettings, volumeStepIndex, index -> {
            volumeStepIndex = index;
            preferences.edit().putInt(VOLUME_STEP, index).apply();
        }, "0,1 дБ", "0,5 дБ", "1 дБ");
        LinearLayout appearance = section(settings, "Тема", 16);
        addChoices(appearance, "Тёмная", "Светлая", !light, dark -> changeTheme(!dark));
        history = section(settings, "Последние подключения", 16);
        var recent = profiles.recent();
        if (!recent.isEmpty()) {
            fillProfile(recent.get(0));
        }
        renderHistory(recent);
        addVersionFooter();
        outputs = card();
        stream = new Output("Эфир", "Stream", "В эфире");
        recording = new Output("Запись", "Record", "Идёт запись");
        add(outputs, stream.row, 0);
        add(outputs, recording.row, 12);

        screen.requestFocus();
        settingsOpen = savedInstanceState != null && savedInstanceState.getBoolean("settingsOpen");
        if (getLastNonConfigurationInstance() instanceof SettingsState previous) {
            settingsOpen = true;
            host.setText(previous.host());
            port.setText(previous.port());
            password.setText(previous.password());
            secure.setChecked(previous.secure());
            target = previous.target();
            targetRemembered = previous.targetRemembered();
            resumeConnection = previous.reconnect();
            scroll.post(() -> scroll.scrollTo(0, previous.scrollY()));
        } else if (!settingsOpen && !recent.isEmpty() && recent.get(0).password() != null) {
            target = recent.get(0);
            targetRemembered = true;
        }
        renderConnection();
    }

    private LinearLayout dashboardCard(int top) {
        LinearLayout block = card();
        block.setPadding(dp(10), dp(8), dp(10), dp(8));
        add(dashboard, block, top);
        return block;
    }

    private LinearLayout dashboardControls(String heading) {
        LinearLayout block = dashboardCard(8);
        TextView label = text(heading, 10, palette.appearance().heading(), true);
        label.setGravity(Gravity.START);
        add(block, label, 0);
        LinearLayout body = column();
        add(block, body, 2);
        return body;
    }

    private void addVersionFooter() {
        LinearLayout footer = new LinearLayout(this);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        TextView version = text("Версия " + BuildConfig.VERSION_NAME, 13, palette.muted(), false);
        footer.addView(version, new LinearLayout.LayoutParams(0, -2, 1));
        Button github = button("GitHub");
        github.setTextSize(13);
        var external = getDrawable(R.drawable.ic_control_external);
        external.setBounds(0, 0, dp(16.2f), dp(16.2f));
        github.setCompoundDrawablePadding(dp(6));
        github.setCompoundDrawablesRelative(null, null, external, null);
        github.setCompoundDrawableTintList(ColorStateList.valueOf(palette.text()));
        describeButton(github, "Открыть исходный код OBS Remote на GitHub");
        styleButton(github, palette.control(), palette.text());
        github.setOnClickListener(view -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, PROJECT_URL));
            } catch (ActivityNotFoundException error) {
                showMessage("Откройте в браузере " + PROJECT_URL);
            }
        });
        footer.addView(github);
        add(settings, footer, 16);
    }

    private void addTapSettings() {
        LinearLayout body = section(settings, "Подтверждение нажатием", 16);
        add(body, text("Сцены в обычном режиме, видимость источников, мьют и сворачивание каналов",
                12, palette.muted(), false), 0);
        addChoices(body, "Двойное", "Одинарное", doubleTapControls, doubleTap -> {
            doubleTapControls = doubleTap;
            getPreferences(MODE_PRIVATE).edit().putBoolean(DOUBLE_TAP_SCENES, doubleTap).apply();
            clearPendingTap();
        });
    }

    private void addChoices(LinearLayout body, String firstLabel, String secondLabel,
                            boolean firstSelected, Consumer<Boolean> onChanged) {
        addChoices(body, firstSelected ? 0 : 1, index -> onChanged.accept(index == 0),
                firstLabel, secondLabel);
    }

    private void addChoices(LinearLayout body, int selected, IntConsumer onChanged, String... labels) {
        RadioGroup choices = new RadioGroup(this);
        choices.setOrientation(RadioGroup.HORIZONTAL);
        for (String label : labels) {
            choices.addView(radioButton(label), new RadioGroup.LayoutParams(0, -2, 1));
        }
        choices.check(choices.getChildAt(selected).getId());
        choices.setOnCheckedChangeListener((group, checkedId) -> {
            View checked = group.findViewById(checkedId);
            if (checked != null) {
                onChanged.accept(group.indexOfChild(checked));
            }
        });
        add(body, choices, 0);
    }

    int volumeStepTenths() {
        return VOLUME_STEP_TENTHS[volumeStepIndex];
    }

    private RadioButton radioButton(String label) {
        RadioButton choice = new RadioButton(this);
        choice.setId(View.generateViewId());
        choice.setText(label);
        choice.setMinHeight(dp(48));
        return choice;
    }

    private void changeTheme(boolean light) {
        if (settingsBeforeThemeChange != null) {
            return;
        }
        settingsBeforeThemeChange = new SettingsState(host.getText().toString(), port.getText().toString(),
                password.getText().toString(), secure.isChecked(), scroll.getScrollY(), target,
                targetRemembered, connected || connecting || retryScheduled);
        getPreferences(MODE_PRIVATE).edit().putBoolean(LIGHT_THEME, light).apply();
        recreate();
    }

    @Override
    public Object onRetainNonConfigurationInstance() {
        return settingsBeforeThemeChange;
    }

    private LinearLayout section(LinearLayout page, String heading, int top) {
        LinearLayout card = card();
        add(page, card, top);
        add(card, text(heading, 20, palette.appearance().heading(), true), 0);
        LinearLayout body = column();
        add(card, body, 12);
        return body;
    }

    private void setPage(boolean showSettings) {
        studioTapScene = "";
        settingsOpen = showSettings;
        renderConnection();
        scroll.scrollTo(0, 0);
    }

    private void syncScene() {
        boolean ready = connected && !collectionChanging;
        String scene = ready ? currentScene : "";
        boolean showMonitor = ready && foreground && !settingsOpen;
        monitor.update(scene, showMonitor);
        boolean studio = Boolean.TRUE.equals(studioMode);
        previewMonitor.update(ready && studio ? previewScene : "", showMonitor && studio);
        streamStats.setRunning(showMonitor);
        thumbnails.setVisible(showMonitor);
        String editedScene = ready && studioMode != null ? (studio ? previewScene : scene) : "";
        sourceControls.setScene(editedScene, studio);
        updateDraftLabel();
        obs.setMetersEnabled(showMonitor && !editedScene.isEmpty());
    }

    private void updateStudioLayout() {
        boolean enabled = Boolean.TRUE.equals(studioMode);
        if (studioLayout == enabled) {
            return;
        }
        studioLayout = enabled;
        previewPanel.setVisibility(enabled ? View.VISIBLE : View.GONE);
        programLabel.setVisibility(enabled ? View.VISIBLE : View.GONE);
        ((LinearLayout.LayoutParams) monitor.view.getLayoutParams()).topMargin = enabled ? dp(3) : 0;
        programPanel.setLayoutParams(new LinearLayout.LayoutParams(0, -2, enabled ? 1 : 2));
        ((ViewGroup) streamStats.view.getParent()).removeView(streamStats.view);
        streamStats.setHorizontal(enabled);
        if (enabled) {
            add(monitorArea, streamStats.view, 4);
        } else {
            var statsSize = new LinearLayout.LayoutParams(0, -2, 1);
            statsSize.setMarginStart(dp(8));
            monitorRow.addView(streamStats.view, statsSize);
        }
    }

    boolean canEditScene() {
        return foreground && connected && !settingsOpen && !collectionChanging
                && studioMode != null && !studioModeBusy && !sceneBusy;
    }

    void onStudioDraftEdited() {
        studioTapScene = "";
        updateDraftLabel();
    }

    private void updateDraftLabel() {
        boolean studio = Boolean.TRUE.equals(studioMode);
        boolean dirty = studio && sourceControls.drafts.hasEdits(previewScene);
        draftLabel.setVisibility(studio ? View.VISIBLE : View.GONE);
        draftLabel.setTextColor(dirty ? palette.accent() : palette.muted());
    }

    private void fillProfile(ConnectionProfiles.Profile profile) {
        host.setText(profile.endpoint().host());
        port.setText(Integer.toString(profile.endpoint().port()));
        password.setText(profile.password());
        secure.setChecked(profile.endpoint().isHttps());
    }

    private void renderHistory(List<ConnectionProfiles.Profile> recent) {
        history.removeAllViews();
        if (recent.isEmpty()) {
            add(history, text("Успешных подключений пока нет", 14, palette.muted(), false), 0);
        }
        for (ConnectionProfiles.Profile profile : recent) {
            Button entry = button(profile.label());
            entry.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            entry.setPadding(dp(12), 0, dp(12), 0);
            styleButton(entry, palette.control(), palette.text());
            entry.setOnClickListener(view -> {
                if (connecting || retryScheduled) {
                    return;
                }
                fillProfile(profile);
                if (profile.password() != null) {
                    connectTo(profile);
                } else if (!connected) {
                    password.requestFocus();
                    showMessage("Введите пароль WebSocket, если он включён в OBS.");
                }
            });
            add(history, entry, history.getChildCount() == 0 ? 0 : 8);
        }
    }

    private void scanQr() {
        if (!getPackageManager().hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) {
            showMessage("Камера недоступна. Введите адрес OBS вручную.");
            return;
        }
        try {
            startActivityForResult(new Intent(this, QrScannerActivity.class), SCAN_OBS_QR);
        } catch (ActivityNotFoundException | SecurityException e) {
            showMessage("Не удалось открыть сканер. Введите адрес OBS вручную.");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode != SCAN_OBS_QR) {
            super.onActivityResult(requestCode, resultCode, data);
            return;
        }
        String contents = data == null ? null : data.getStringExtra(QrScannerActivity.EXTRA_CONTENTS);
        if (resultCode == RESULT_OK && contents != null) {
            try {
                fillProfile(ConnectionProfiles.fromQr(contents));
                showMessage(null);
            } catch (IllegalArgumentException e) {
                showMessage("Этот QR не содержит адрес подключения OBS.");
            }
        }
    }

    private void showOutputs() {
        if (outputs.getParent() instanceof ViewGroup parent) {
            parent.removeView(outputs);
        }
        ScrollView controls = new ScrollView(this);
        controls.addView(outputs);
        outputDialog = new AlertDialog.Builder(this)
                .setTitle("Эфир и запись")
                .setView(controls)
                .setPositiveButton("Готово", null)
                .create();
        outputDialog.setOnDismissListener(dialog -> outputDialog = null);
        outputDialog.show();
    }

    @Override
    public void onBackPressed() {
        if (settingsOpen) {
            setPage(false);
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        outState.putBoolean("settingsOpen", settingsOpen);
        super.onSaveInstanceState(outState);
    }

    @Override
    protected void onStart() {
        super.onStart();
        foreground = true;
        if (resumeConnection && target != null && !connected && !connecting) {
            retryCount = 0;
            startConnection(true);
        } else {
            syncScene();
        }
    }

    @Override
    protected void onStop() {
        clearPendingTap();
        studioTapScene = "";
        boolean hasSession = connected || connecting || retryScheduled;
        resumeConnection = hasSession || !settingsOpen;
        foreground = false;
        cancelRetry();
        if (hasSession) {
            // Android can suspend a background socket. Start a fresh one when we return.
            obs.disconnect();
            resetConnectionUi(null);
        } else {
            syncScene();
        }
        super.onStop();
    }

    private void toggleConnection() {
        if (connecting || connected || retryScheduled) {
            cancelRetry();
            target = null;
            obs.disconnect();
            resetConnectionUi(null);
            return;
        }

        String hostname = host.getText().toString().trim();
        String portNumber = port.getText().toString().trim();
        HttpUrl endpoint;
        try {
            endpoint = ObsConnection.endpoint(hostname, Integer.parseInt(portNumber), secure.isChecked());
        } catch (IllegalArgumentException error) {
            showMessage("Введите IP-адрес или имя компьютера и порт от 1 до 65535.");
            return;
        }

        connectTo(new ConnectionProfiles.Profile(endpoint, password.getText().toString()));
    }

    private void connectTo(ConnectionProfiles.Profile profile) {
        if (connected && target.endpoint().equals(profile.endpoint())) {
            setPage(false);
            return;
        }
        cancelRetry();
        if (connected) {
            obs.disconnect();
            resetConnectionUi(null);
        }
        target = profile;
        targetRemembered = false;
        retryCount = 0;
        if (host.getWindowToken() != null) {
            ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
                    .hideSoftInputFromWindow(host.getWindowToken(), 0);
        }
        startConnection(false);
    }

    private void startConnection(boolean automatic) {
        cancelRetry();
        if (!foreground || target == null || connecting || connected) {
            return;
        }
        automaticAttempt = automatic;
        connecting = true;
        showMessage(null);
        renderConnection();
        obs.connect(target.endpoint(), target.password());
    }

    private void cancelRetry() {
        connectionHandler.removeCallbacks(retryConnection);
        retryScheduled = false;
    }

    @Override
    public void onConnected() {
        connecting = false;
        connected = true;
        retryCount = 0;
        if (!targetRemembered) {
            profiles.remember(target);
            renderHistory(profiles.recent());
            targetRemembered = true;
        }
        if (automaticAttempt) {
            renderConnection();
        } else {
            setPage(false);
        }
        automaticAttempt = true;
        refreshStudioMode();
        refreshScenes();
        stream.refresh();
        recording.refresh();
    }

    @Override
    public void onDisconnected(String reason, boolean retryable) {
        if (!retryable) {
            target = null;
        }
        if (target != null && foreground && retryCount < RECONNECT_DELAYS_MS.length) {
            retryScheduled = true;
            connectionHandler.postDelayed(retryConnection, RECONNECT_DELAYS_MS[retryCount++]);
        }
        resetConnectionUi(retryScheduled ? null : reason);
    }

    private void resetConnectionUi(String reason) {
        if (stopDialog != null) {
            stopDialog.dismiss();
        }
        if (outputDialog != null) {
            outputDialog.dismiss();
        }
        connecting = false;
        connected = false;
        collectionChanging = false;
        scenes.clear();
        currentScene = "";
        previewScene = "";
        studioTapScene = "";
        studioMode = null;
        studioModeBusy = false;
        studioRevision++;
        previewRevision++;
        sourceControls.drafts.clear();
        updateStudioLayout();
        monitor.resetConnection();
        previewMonitor.resetConnection();
        streamStats.reset();
        thumbnails.reset();
        sceneBusy = false;
        scenesLoaded = false;
        sceneListRefreshing = false;
        sceneListDirty = false;
        stream.reset();
        recording.reset();
        renderConnection();
        showMessage(reason);
    }

    @Override
    public void onEvent(String type, JSONObject data) {
        switch (type) {
            case "StudioModeStateChanged":
                studioRevision++;
                applyStudioMode(data.optBoolean("studioModeEnabled"));
                break;
            case "CurrentPreviewSceneChanged":
                if (!collectionChanging && Boolean.TRUE.equals(studioMode)) {
                    previewRevision++;
                    previewScene = data.optString("sceneName");
                    if (!previewScene.equals(studioTapScene)) {
                        studioTapScene = "";
                    }
                    renderScenes();
                    syncScene();
                }
                break;
            case "CurrentProgramSceneChanged":
                if (collectionChanging) {
                    break;
                }
                sceneRevision++;
                currentScene = data.optString("sceneName");
                studioTapScene = "";
                renderScenes();
                syncScene();
                break;
            case "SceneListChanged":
                sourceControls.refreshSoon();
                refreshScenes();
                break;
            case "SceneNameChanged":
                sourceControls.drafts.clear();
                updateDraftLabel();
                sourceControls.refreshSoon();
                refreshScenes();
                break;
            case "SceneCreated":
            case "SceneRemoved":
                if (type.equals("SceneRemoved")) {
                    sourceControls.drafts.clear(data.optString("sceneName"));
                    updateDraftLabel();
                }
                thumbnails.invalidate(data.optString("sceneName"));
                refreshScenes();
                break;
            case "CurrentSceneCollectionChanging":
                collectionChanging = true;
                collectionRevision++;
                sceneRevision++;
                currentScene = "";
                previewScene = "";
                previewRevision++;
                studioTapScene = "";
                sourceControls.drafts.clear();
                thumbnails.reset();
                scenes.clear();
                scenesLoaded = false;
                if (stopDialog != null) {
                    stopDialog.dismiss();
                }
                if (outputDialog != null) {
                    outputDialog.dismiss();
                }
                renderConnection();
                break;
            case "CurrentSceneCollectionChanged":
                collectionChanging = false;
                renderConnection();
                refreshScenes();
                stream.refresh();
                recording.refresh();
                break;
            case "StreamStateChanged":
                stream.event(data);
                streamStats.onStreamEvent(data);
                break;
            case "RecordStateChanged":
                recording.event(data);
                break;
            case "SceneItemEnableStateChanged":
            case "SceneItemCreated":
            case "SceneItemRemoved":
            case "SceneItemListReindexed":
                thumbnails.invalidate(data.optString("sceneName"));
                if (!collectionChanging) {
                    sourceControls.onEvent(type, data);
                }
                break;
            default:
                if (!collectionChanging) {
                    sourceControls.onEvent(type, data);
                }
                break;
        }
    }

    private void refreshStudioMode() {
        if (!connected) {
            return;
        }
        int version = studioRevision;
        obs.request("GetStudioModeEnabled", null, (data, error) -> {
            if (version == studioRevision) {
                if (error == null) {
                    applyStudioMode(data.optBoolean("studioModeEnabled"));
                } else {
                    showMessage(error);
                }
            }
        });
    }

    private void applyStudioMode(boolean enabled) {
        if (studioMode != null && studioMode == enabled) {
            return;
        }
        studioMode = enabled;
        studioTapScene = "";
        previewScene = "";
        previewRevision++;
        updateStudioLayout();
        renderConnection();
        if (enabled) {
            refreshScenes();
        }
    }

    private void toggleStudioMode() {
        if (!connected || collectionChanging || sceneBusy || studioModeBusy) {
            return;
        }
        if (studioMode == null) {
            refreshStudioMode();
            return;
        }
        boolean next = !studioMode;
        int version = studioRevision;
        studioModeBusy = true;
        studioTapScene = "";
        renderConnection();
        obs.request("SetStudioModeEnabled", ObsConnection.json("studioModeEnabled", next), (data, error) -> {
            studioModeBusy = false;
            if (error == null && version == studioRevision) {
                applyStudioMode(next);
            }
            showMessage(error);
            renderConnection();
        });
    }

    private void renderConnection() {
        boolean connectionPending = connecting || retryScheduled;
        connectionDot.setVisibility(connected ? View.VISIBLE : View.GONE);
        connectionButton.setText(connected ? "Отключиться" : connectionPending ? "Отменить" : "Подключиться");
        styleButton(connectionButton, palette.control(), palette.text());
        host.setEnabled(!connectionPending && !connected);
        port.setEnabled(!connectionPending && !connected);
        password.setEnabled(!connectionPending && !connected);
        secure.setEnabled(!connectionPending && !connected);
        qrButton.setEnabled(!connectionPending && !connected);
        styleButton(qrButton, palette.control(), palette.text());
        title.setText(settingsOpen ? "Настройки" : "OBS Remote");
        title.setContentDescription(title.getText() + (connected ? " · Подключено"
                : connectionPending ? " · Подключение" : " · Не подключено"));
        navigation.setImageResource(settingsOpen ? R.drawable.ic_control_back : R.drawable.ic_control_settings);
        describeButton(navigation, settingsOpen ? "На главную" : "Настройки");
        dashboard.setVisibility(settingsOpen ? View.GONE : View.VISIBLE);
        monitorArea.setVisibility(settingsOpen ? View.GONE : View.VISIBLE);
        settings.setVisibility(settingsOpen ? View.VISIBLE : View.GONE);
        renderOutputIcon();
        renderStudioIcon();
        renderScenes();
        syncScene();
    }

    private void renderStudioIcon() {
        boolean enabled = Boolean.TRUE.equals(studioMode);
        studioButton.setVisibility(settingsOpen ? View.GONE : View.VISIBLE);
        studioButton.setEnabled(connected && !collectionChanging && !studioModeBusy && !sceneBusy);
        studioButton.setSelected(enabled);
        describeButton(studioButton, enabled ? "Выключить режим студии" : "Включить режим студии");
        styleIconButton(studioButton, enabled ? palette.greenControl() : palette.control(),
                enabled ? palette.accent() : palette.text());
    }

    private void renderOutputIcon() {
        if (stream == null || recording == null) {
            return;
        }
        boolean streaming = Boolean.TRUE.equals(stream.active);
        boolean writing = Boolean.TRUE.equals(recording.active);
        boolean active = streaming || writing;
        outputsButton.setVisibility(settingsOpen ? View.GONE : View.VISIBLE);
        outputsButton.setEnabled(connected && !collectionChanging);
        outputsButton.setSelected(active);
        describeButton(outputsButton, streaming && writing ? "Эфир и запись активны"
                : streaming ? "Эфир и запись · Идёт эфир"
                : writing ? "Эфир и запись · Идёт запись" : "Эфир и запись");
        styleIconButton(outputsButton, active ? palette.redControl() : palette.control(), Color.RED);
    }

    private void refreshScenes() {
        if (collectionChanging) {
            return;
        }
        if (sceneListRefreshing) {
            sceneListDirty = true;
            return;
        }
        sceneListRefreshing = true;
        int version = sceneRevision;
        int previewVersion = previewRevision;
        int collection = collectionRevision;
        if (!scenesLoaded) {
            renderScenes();
        }
        obs.request("GetSceneList", null, (data, error) -> {
            sceneListRefreshing = false;
            if (collectionChanging) {
                return;
            }
            if (collection != collectionRevision) {
                sceneListDirty = false;
                refreshScenes();
                return;
            }
            if (error != null) {
                showMessage(error);
            } else {
                scenesLoaded = true;
                if (version == sceneRevision) {
                    currentScene = data.isNull("currentProgramSceneName")
                            ? "" : data.optString("currentProgramSceneName");
                }
                if (previewVersion == previewRevision && Boolean.TRUE.equals(studioMode)) {
                    previewScene = data.isNull("currentPreviewSceneName")
                            ? "" : data.optString("currentPreviewSceneName");
                }
                scenes.clear();
                JSONArray list = data.optJSONArray("scenes");
                if (list != null) {
                    // The WebSocket scene array is ordered from bottom to top in OBS.
                    for (int i = list.length() - 1; i >= 0; i--) {
                        JSONObject scene = list.optJSONObject(i);
                        if (scene != null && scene.has("sceneName")) {
                            scenes.add(scene.optString("sceneName"));
                        }
                    }
                }
            }
            renderScenes();
            syncScene();
            if (sceneListDirty) {
                sceneListDirty = false;
                refreshScenes();
            }
        });
    }

    private void renderScenes() {
        clearPendingTap();
        if (sceneConfirmDialog != null) {
            sceneConfirmDialog.dismiss();
            sceneConfirmDialog = null;
        }
        thumbnails.clearTiles();
        sceneGrid.removeAllViews();
        if (!connected || collectionChanging) {
            String status = "Подключитесь к OBS в настройках";
            if (collectionChanging) {
                status = "OBS меняет коллекцию сцен…";
            } else if (connecting || retryScheduled) {
                status = targetRemembered ? "Восстанавливаем связь с OBS…" : "Подключаемся к OBS…";
            }
            add(sceneGrid, text(status, 14, palette.muted(), false), 0);
            return;
        }
        if (scenes.isEmpty()) {
            if (scenesLoaded) {
                add(sceneGrid, text("В OBS нет сцен", 15, palette.muted(), false), 4);
            } else {
                Button reload = button(sceneListRefreshing ? "Загружаем сцены…" : "Обновить сцены");
                styleButton(reload, palette.control(), palette.text());
                reload.setEnabled(connected && !sceneListRefreshing);
                reload.setOnClickListener(view -> refreshScenes());
                add(sceneGrid, reload, 4);
            }
            return;
        }
        LinearLayout row = null;
        for (int i = 0; i < scenes.size(); i++) {
            if (i % 2 == 0) {
                row = new LinearLayout(this);
                row.setClipChildren(false);
                add(sceneGrid, row, i == 0 ? 0 : 8);
            }
            String scene = scenes.get(i);
            FrameLayout tile = sceneTile(scene);
            LinearLayout.LayoutParams cell = new LinearLayout.LayoutParams(0, dp(74), 1);
            if (i % 2 != 0) {
                cell.setMarginStart(dp(8));
            }
            row.addView(tile, cell);
            if (i % 2 == 0 && i == scenes.size() - 1) {
                View spacer = new View(this);
                LinearLayout.LayoutParams blank = new LinearLayout.LayoutParams(0, 1, 1);
                blank.setMarginStart(dp(8));
                row.addView(spacer, blank);
            }
        }
        thumbnails.schedule();
    }

    private FrameLayout sceneTile(String scene) {
        boolean studio = Boolean.TRUE.equals(studioMode);
        boolean onAir = scene.equals(currentScene);
        boolean selected = scene.equals(studio ? previewScene : currentScene);
        FrameLayout tile = new FrameLayout(this);
        tile.setBackground(shape(studio && onAir ? Color.RED : selected ? palette.accent() : palette.control()));
        tile.setClipToOutline(true);
        tile.setAddStatesFromChildren(true);
        addControlDepth(tile);
        tile.setPadding(dp(2), dp(2), dp(2), dp(2));
        FrameLayout surface = tile;
        if (studio && onAir && selected) {
            surface = new FrameLayout(this);
            surface.setBackground(shape(palette.accent()));
            surface.setAddStatesFromChildren(true);
            surface.setPadding(dp(2), dp(2), dp(2), dp(2));
            tile.addView(surface, new FrameLayout.LayoutParams(-1, -1));
        }
        ImageView thumbnail = new ImageView(this);
        thumbnail.setScaleType(ImageView.ScaleType.CENTER_CROP);
        thumbnail.setBackground(gradient(0xFF4A4A47, 0xFF2D2E2D, 12));
        thumbnail.setClipToOutline(true);
        surface.addView(thumbnail, new FrameLayout.LayoutParams(-1, -1));
        thumbnails.bind(scene, thumbnail);

        Button select = button(scene);
        select.setStateListAnimator(null);
        select.setGravity(Gravity.START | Gravity.BOTTOM);
        select.setPadding(dp(10), dp(5), dp(10), dp(8));
        select.setMaxLines(2);
        select.setEllipsize(TextUtils.TruncateAt.END);
        select.setTextColor(getColor(selected ? R.color.dark_accent : R.color.dark_text));
        select.setSelected(selected);
        select.setEnabled(canEditScene() && (studio || !selected));
        String role = studio && onAir ? selected ? ", эфир и предпросмотр" : ", в эфире"
                : selected ? studio ? ", предпросмотр" : ", активная сцена" : "";
        select.setContentDescription(scene + role);
        GradientDrawable shade = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] {0x181A1A19, 0xE6252523});
        shade.setCornerRadius(dp(12));
        select.setBackground(new RippleDrawable(ColorStateList.valueOf(0x558C9BAA), shade,
                shape(Color.WHITE)));
        var highlight = shape(Color.TRANSPARENT);
        highlight.setCornerRadius(dp(12));
        highlight.setStroke(dp(1), 0x55FFFFFF);
        select.setForeground(highlight);
        surface.addView(select, new FrameLayout.LayoutParams(-1, -1));
        select.setOnClickListener(view -> tapScene(scene, tile));
        return tile;
    }

    private void tapScene(String scene, FrameLayout tile) {
        if (!canEditScene() || !scenes.contains(scene)) {
            return;
        }
        if (Boolean.TRUE.equals(studioMode)) {
            clearPendingTap();
            tapStudioScene(scene, touchExplorationEnabled());
            return;
        }
        runTap(tile, scene, "Переключить сцену?", "Переключить", () -> selectScene(scene));
    }

    void tapSceneControl(View control, Runnable action) {
        studioTapScene = "";
        runTap(control, control.getContentDescription(), "Изменить состояние?", "Подтвердить", action);
    }

    private boolean touchExplorationEnabled() {
        AccessibilityManager accessibility = getSystemService(AccessibilityManager.class);
        return accessibility != null && accessibility.isTouchExplorationEnabled();
    }

    private void runTap(View target, CharSequence label, String title, String button, Runnable action) {
        long now = SystemClock.uptimeMillis();
        int timeout = ViewConfiguration.getDoubleTapTimeout();
        boolean confirmed = pendingTapTarget == target && now - firstTapAt <= timeout;
        clearPendingTap();
        if (!doubleTapControls || confirmed) {
            action.run();
        } else if (touchExplorationEnabled()) {
            confirmSceneAction(label, title, button, action);
        } else {
            pendingTapTarget = target;
            pendingTapForeground = target.getForeground();
            firstTapAt = now;
            var outline = shape(Color.TRANSPARENT);
            outline.setStroke(dp(2), palette.accent());
            target.setForeground(pendingTapForeground == null ? outline
                    : new LayerDrawable(new Drawable[] {pendingTapForeground, outline}));
            connectionHandler.postDelayed(clearPendingTap, timeout);
        }
    }

    private void confirmSceneAction(CharSequence label, String title, String button, Runnable action) {
        if (sceneConfirmDialog != null) {
            sceneConfirmDialog.dismiss();
        }
        sceneConfirmDialog = new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(label)
                .setNegativeButton("Отмена", null)
                .setPositiveButton(button, (dialog, which) -> action.run())
                .create();
        sceneConfirmDialog.setOnDismissListener(dialog -> {
            if (sceneConfirmDialog == dialog) {
                sceneConfirmDialog = null;
            }
        });
        sceneConfirmDialog.show();
    }

    private void tapStudioScene(String scene, boolean touchExploration) {
        if (touchExploration && scene.equals(previewScene)) {
            confirmSceneAction(scene, "Отправить сцену в эфир?", "В эфир",
                    () -> publishStudioScene(scene));
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (!touchExploration && scene.equals(studioTapScene)
                && now - studioTapAt <= ViewConfiguration.getDoubleTapTimeout()) {
            publishStudioScene(scene);
            return;
        }
        studioTapScene = scene;
        studioTapAt = now;
        if (scene.equals(previewScene)) {
            return;
        }
        int version = ++previewRevision;
        previewScene = scene;
        showMessage(null);
        renderScenes();
        syncScene();
        obs.request("SetCurrentPreviewScene", ObsConnection.json("sceneName", scene), (data, error) -> {
            if (error != null && version == previewRevision) {
                studioTapScene = "";
                showMessage(error);
                refreshScenes();
            }
        });
    }

    private void publishStudioScene(String scene) {
        if (!canEditScene() || !Boolean.TRUE.equals(studioMode) || !scene.equals(previewScene)
                || !scenes.contains(scene)) {
            return;
        }
        studioTapScene = "";
        sceneBusy = true;
        showMessage(null);
        renderConnection();
        JSONArray requests = new JSONArray();
        requests.put(ObsConnection.command("SetCurrentPreviewScene", ObsConnection.json("sceneName", scene)));
        sourceControls.drafts.appendCommands(scene, requests);
        requests.put(ObsConnection.command("TriggerStudioModeTransition", null));
        obs.requestBatch(requests, (data, error) -> {
            sceneBusy = false;
            if (error == null) {
                sourceControls.drafts.clear(scene);
            }
            showMessage(error);
            sourceControls.refreshSoon();
            refreshScenes();
            renderConnection();
        });
    }

    void clearPendingTap(View target) {
        if (pendingTapTarget == target) {
            clearPendingTap();
        }
    }

    void clearPendingTap() {
        connectionHandler.removeCallbacks(clearPendingTap);
        if (pendingTapTarget != null) {
            pendingTapTarget.setForeground(pendingTapForeground);
            pendingTapTarget = null;
            pendingTapForeground = null;
        }
    }

    private void selectScene(String scene) {
        if (!canEditScene() || !Boolean.FALSE.equals(studioMode)
                || scene.equals(currentScene) || !scenes.contains(scene)) {
            return;
        }
        sceneBusy = true;
        showMessage(null);
        renderScenes();
        obs.request("SetCurrentProgramScene", ObsConnection.json("sceneName", scene), (data, error) -> {
            sceneBusy = false;
            showMessage(error);
            refreshScenes();
            renderScenes();
        });
    }

    private final class Output {
        private final String label;
        private final String type;
        private final String runningLabel;
        private final LinearLayout row = column();
        private final TextView status = text("", 14, palette.muted(), false);
        private final Button action = button("");
        private Boolean active;
        private boolean busy;
        private boolean transitioning;
        private String detail;
        private int revision;

        Output(String label, String type, String runningLabel) {
            this.label = label;
            this.type = type;
            this.runningLabel = runningLabel;
            add(row, text(label, 17, palette.text(), true), 0);
            add(row, status, 4);
            add(row, action, 8);
            action.setOnClickListener(view -> {
                if (active == null) {
                    refresh();
                } else if (active) {
                    stopDialog = new AlertDialog.Builder(MainActivity.this)
                            .setTitle("Остановить " + label.toLowerCase(java.util.Locale.ROOT) + "?")
                            .setNegativeButton("Отмена", null)
                            .setPositiveButton("Остановить", (dialog, which) -> send(false))
                            .create();
                    stopDialog.setOnDismissListener(dialog -> stopDialog = null);
                    stopDialog.show();
                } else {
                    send(true);
                }
            });
            render();
        }

        void reset() {
            active = null;
            busy = false;
            transitioning = false;
            detail = null;
            render();
        }

        void refresh() {
            if (collectionChanging) {
                busy = false;
                render();
                return;
            }
            busy = true;
            render();
            int version = revision;
            obs.request("Get" + type + "Status", null, (data, error) -> {
                if (error == null && version == revision && !data.isNull("outputActive")) {
                    active = data.optBoolean("outputActive");
                    if (!transitioning) {
                        detail = data.optBoolean("outputPaused") ? "На паузе"
                                : data.optBoolean("outputReconnecting") ? "Восстанавливается связь" : null;
                    }
                }
                busy = false;
                if (error != null) {
                    showMessage(error);
                }
                render();
            });
        }

        void event(JSONObject data) {
            revision++;
            String state = data.optString("outputState");
            transitioning = state.equals("OBS_WEBSOCKET_OUTPUT_STARTING")
                    || state.equals("OBS_WEBSOCKET_OUTPUT_STOPPING");
            detail = state.equals("OBS_WEBSOCKET_OUTPUT_PAUSED") ? "На паузе"
                    : state.equals("OBS_WEBSOCKET_OUTPUT_RECONNECTING") ? "Восстанавливается связь" : null;
            active = data.optBoolean("outputActive");
            render();
        }

        private void send(boolean start) {
            if (!connected || collectionChanging || busy || transitioning
                    || active == null || active == start) {
                return;
            }
            busy = true;
            showMessage(null);
            render();
            obs.request((start ? "Start" : "Stop") + type, null, (data, error) -> {
                showMessage(error);
                refresh();
            });
        }

        private void render() {
            boolean running = Boolean.TRUE.equals(active);
            String statusLabel = running ? runningLabel : "Выключено";
            if (active == null) {
                statusLabel = busy ? "Проверяем состояние…" : "Состояние неизвестно";
            }
            if (transitioning) {
                statusLabel = "Состояние меняется…";
            } else if (detail != null) {
                statusLabel = detail;
            }
            status.setText(statusLabel);
            status.setTextColor(running ? palette.accent() : palette.muted());
            action.setText(active == null ? "Обновить статус"
                    : (running ? "Остановить " : "Начать ") + label.toLowerCase(java.util.Locale.ROOT));
            action.setEnabled(!busy && !transitioning);
            styleButton(action, palette.control(), running ? palette.red() : palette.text());
            renderOutputIcon();
        }
    }

    void showMessage(String value) {
        message.setText(value);
        message.setVisibility(value == null ? View.GONE : View.VISIBLE);
    }

    int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setClipChildren(false);
        layout.setClipToPadding(false);
        return layout;
    }

    private LinearLayout card() {
        LinearLayout layout = column();
        layout.setBackground(cardBackground());
        layout.setElevation(dp(5));
        layout.setPadding(dp(16), dp(16), dp(16), dp(16));
        return layout;
    }

    private Drawable screenBackground() {
        var base = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] {palette.background(), palette.appearance().screenEnd()});
        var glow = new GradientDrawable();
        glow.setColors(new int[] {palette.appearance().screenGlow(), palette.appearance().screenGlow() & 0x00FFFFFF});
        glow.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        glow.setGradientCenter(0.06f, 0.06f);
        glow.setGradientRadius(getResources().getDisplayMetrics().widthPixels * 1.15f);
        var grain = Bitmap.createBitmap(24, 8, Bitmap.Config.ARGB_8888);
        for (int y = 0; y < grain.getHeight(); y += 2) {
            for (int x = 0; x < grain.getWidth(); x++) {
                if ((x + y * 3) % 17 < 12) {
                    grain.setPixel(x, y, y % 4 == 0 ? 0x07FFFFFF : 0x07000000);
                }
            }
        }
        grain.setDensity(Bitmap.DENSITY_NONE);
        var satin = new BitmapDrawable(getResources(), grain);
        satin.setTileModeXY(Shader.TileMode.REPEAT, Shader.TileMode.REPEAT);
        satin.setFilterBitmap(false);
        return new LayerDrawable(new Drawable[] {base, glow, satin});
    }

    private GradientDrawable cardBackground() {
        var surface = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] {palette.surface(), palette.appearance().surfaceEnd()});
        surface.setCornerRadius(dp(20));
        surface.setStroke(dp(1), palette.appearance().outline());
        return surface;
    }

    private GradientDrawable gradient(int start, int end, int radius) {
        var drawable = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[] {start, end});
        drawable.setCornerRadius(dp(radius));
        return drawable;
    }

    void add(LinearLayout parent, View view, int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(top);
        parent.addView(view, params);
    }

    TextView text(String value, float size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        if (bold) {
            view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        }
        return view;
    }

    private EditText field(String hint, int type) {
        EditText field = new EditText(this);
        field.setSingleLine();
        field.setInputType(type);
        field.setHint(hint);
        field.setTextSize(16);
        field.setTextColor(palette.text());
        field.setHintTextColor(palette.muted());
        field.setBackground(controlBackground(palette.control()));
        field.setPadding(dp(14), dp(10), dp(14), dp(10));
        field.setMinHeight(dp(52));
        return field;
    }

    Button button(String label) {
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setLetterSpacing(0);
        button.setText(label);
        button.setTextSize(16);
        button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        button.setMinHeight(dp(45));
        button.setMinimumHeight(0);
        addControlDepth(button);
        return button;
    }

    ImageButton iconButton(int drawable, String description) {
        ImageButton icon = new ImageButton(this);
        icon.setImageResource(drawable);
        icon.setScaleType(ImageView.ScaleType.CENTER);
        addControlDepth(icon);
        icon.setPadding(0, 0, 0, 0);
        describeButton(icon, description);
        styleIconButton(icon, palette.control(), palette.text());
        return icon;
    }

    private void addControlDepth(View control) {
        control.setStateListAnimator(AnimatorInflater.loadStateListAnimator(this, R.animator.control_depth));
    }

    LinearLayout.LayoutParams iconButtonSize() {
        int size = dp(ICON_TOUCH_SIZE);
        return new LinearLayout.LayoutParams(size, size);
    }

    void describeButton(View button, String description) {
        button.setContentDescription(description);
        button.setTooltipText(description);
    }

    void styleButton(Button button, int fill, int color) {
        button.setTextColor(color);
        styleControlBackground(button, buttonSurface(fill));
    }

    void styleCompactButton(Button button) {
        button.setGravity(Gravity.CENTER);
        button.setTextColor(palette.text());
        styleControlBackground(button, insetButtonSurface(palette.control(), 24));
        button.setPadding(0, 0, 0, 0);
    }

    void styleIconButton(ImageButton button, int fill, int color) {
        button.setImageTintList(ColorStateList.valueOf(color));
        styleIconBackground(button, fill);
    }

    void styleMixerIcon(ImageButton button, int fill, int color, boolean compact) {
        button.setScaleType(compact ? ImageView.ScaleType.CENTER_INSIDE : ImageView.ScaleType.CENTER);
        if (!compact) {
            styleIconButton(button, fill, color);
            return;
        }
        button.setImageTintList(ColorStateList.valueOf(color));
        styleControlBackground(button, insetButtonSurface(fill, ICON_BUTTON_SIZE / 2));
        int iconInset = (dp(ICON_TOUCH_SIZE) - dp(16)) / 2;
        button.setPadding(iconInset, iconInset, iconInset, iconInset);
    }

    void styleIconBackground(ImageButton button, int fill) {
        styleControlBackground(button, insetButtonSurface(fill, ICON_BUTTON_SIZE));
        button.setPadding(0, 0, 0, 0);
    }

    private Drawable insetButtonSurface(int fill, float visibleSize) {
        int difference = dp(ICON_TOUCH_SIZE) - dp(visibleSize);
        int inset = difference / 2;
        return new InsetDrawable(buttonSurface(fill), inset, inset, difference - inset, difference - inset);
    }

    private void styleControlBackground(View button, Drawable fill) {
        button.setAlpha(button.isEnabled() || button.isSelected() ? 1f : 0.76f);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x18000000), fill, null));
    }

    private Drawable buttonSurface(int fill) {
        int edge = ColorUtils.blendARGB(fill, Color.BLACK, 0.32f);
        int base = fill == palette.control() ? palette.appearance().controlEnd() : fill;
        var raisedFace = buttonFace(fill, base, 0.26f);
        var pressedFace = buttonFace(fill, base, 0.09f);
        int depth = dp(2);
        var raised = new LayerDrawable(new Drawable[] {
                shape(edge), new InsetDrawable(raisedFace, 0, 0, 0, depth)});
        var states = new StateListDrawable();
        states.addState(new int[] {android.R.attr.state_pressed},
                new InsetDrawable(pressedFace, 0, depth, 0, 0));
        states.addState(new int[0], raised);
        return states;
    }

    private GradientDrawable buttonFace(int fill, int base, float shine) {
        int top = ColorUtils.blendARGB(fill, Color.WHITE, shine);
        var face = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[] {top, base});
        face.setCornerRadius(dp(14));
        face.setStroke(dp(1), ColorUtils.blendARGB(top, Color.WHITE, 0.25f));
        return face;
    }

    private GradientDrawable controlBackground(int fill) {
        if (fill == palette.control()) {
            var control = gradient(fill, palette.appearance().controlEnd(), 14);
            control.setStroke(dp(1), palette.appearance().outline());
            return control;
        }
        return shape(fill);
    }

    GradientDrawable shape(int color) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(14));
        return shape;
    }

    @Override
    protected void onDestroy() {
        cancelRetry();
        clearPendingTap();
        if (sceneConfirmDialog != null) {
            sceneConfirmDialog.dismiss();
        }
        sourceControls.setScene("", false);
        monitor.dispose();
        previewMonitor.dispose();
        streamStats.reset();
        thumbnails.dispose();
        if (stopDialog != null) {
            stopDialog.dismiss();
        }
        if (outputDialog != null) {
            outputDialog.dismiss();
        }
        obs.dispose();
        super.onDestroy();
    }
}
