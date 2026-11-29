package app.obsremote;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.ComponentActivity;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.camera.core.Camera;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.ImageProxy;
import androidx.camera.core.Preview;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.view.PreviewView;
import androidx.core.content.ContextCompat;

import com.google.common.util.concurrent.ListenableFuture;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public final class QrScannerActivity extends ComponentActivity {
    static final String EXTRA_CONTENTS = "app.obsremote.QR_CONTENTS";

    private final ExecutorService frames = Executors.newSingleThreadExecutor();
    private final AtomicBoolean found = new AtomicBoolean();
    private final QrFrameDecoder decoder = new QrFrameDecoder();
    private ImageAnalysis analysis;
    private PreviewView previewView;
    private TextView status;
    private long nextScan;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        createView();
        var permission = registerForActivityResult(new ActivityResultContracts.RequestPermission(),
                granted -> {
                    if (granted) {
                        openCamera();
                    } else {
                        status.setText("Разрешите доступ к камере в настройках Android или введите адрес OBS вручную.");
                    }
                });
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            openCamera();
        } else if (savedInstanceState == null) {
            permission.launch(Manifest.permission.CAMERA);
        }
    }

    private void createView() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(getColor(R.color.dark_background));
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                var safe = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout());
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
                return insets;
            });
        }

        status = new TextView(this);
        status.setText("Ожидаем доступ к камере…");
        status.setTextColor(Color.WHITE);
        status.setTextSize(17);
        status.setGravity(Gravity.CENTER);
        status.setAccessibilityLiveRegion(TextView.ACCESSIBILITY_LIVE_REGION_POLITE);
        int padding = Math.round(16 * getResources().getDisplayMetrics().density);
        status.setPadding(padding, padding, padding, padding);
        root.addView(status, new LinearLayout.LayoutParams(-1, -2));

        previewView = new PreviewView(this);
        previewView.setImplementationMode(PreviewView.ImplementationMode.COMPATIBLE);
        previewView.setBackgroundColor(Color.BLACK);
        root.addView(previewView, new LinearLayout.LayoutParams(-1, 0, 1));

        Button close = new Button(this);
        close.setText("Закрыть");
        close.setAllCaps(false);
        close.setOnClickListener(view -> finish());
        root.addView(close, new LinearLayout.LayoutParams(-1, -2));
        setContentView(root);
    }

    private void openCamera() {
        status.setText("Открываем камеру…");
        try {
            ListenableFuture<ProcessCameraProvider> provider = ProcessCameraProvider.getInstance(this);
            provider.addListener(() -> bindCamera(provider), ContextCompat.getMainExecutor(this));
        } catch (RuntimeException e) {
            showUnavailable();
        }
    }

    private void bindCamera(ListenableFuture<ProcessCameraProvider> future) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        try {
            ProcessCameraProvider provider = future.get();
            CameraSelector lens = provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)
                    ? CameraSelector.DEFAULT_BACK_CAMERA : CameraSelector.DEFAULT_FRONT_CAMERA;
            Preview preview = new Preview.Builder().build();
            preview.setSurfaceProvider(previewView.getSurfaceProvider());
            analysis = new ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build();
            analysis.setAnalyzer(frames, this::analyze);
            Camera camera = provider.bindToLifecycle(this, lens, preview, analysis);
            camera.getCameraInfo().getCameraState().observe(this, state -> {
                if (state.getError() == null) {
                    status.setText("Наведите камеру на QR подключения OBS");
                } else {
                    showUnavailable();
                }
            });
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            showUnavailable();
        } catch (ExecutionException | androidx.camera.core.CameraInfoUnavailableException
                 | RuntimeException e) {
            showUnavailable();
        }
    }

    private void analyze(ImageProxy image) {
        try {
            long now = SystemClock.elapsedRealtime();
            if (found.get() || now < nextScan) {
                return;
            }
            nextScan = now + 120;
            ImageProxy.PlaneProxy[] planes = image.getPlanes();
            if (planes.length == 0) {
                return;
            }
            ImageProxy.PlaneProxy y = planes[0];
            String contents = decoder.decode(y.getBuffer(), image.getWidth(), image.getHeight(),
                    y.getRowStride(), y.getPixelStride());
            if (contents != null && found.compareAndSet(false, true)) {
                runOnUiThread(() -> {
                    if (!isFinishing() && !isDestroyed()) {
                        setResult(RESULT_OK, new Intent().putExtra(EXTRA_CONTENTS, contents));
                        finish();
                    }
                });
            }
        } finally {
            image.close();
        }
    }

    private void showUnavailable() {
        status.setText("Не удалось открыть камеру. Закройте сканер и введите адрес OBS вручную.");
    }

    @Override
    protected void onDestroy() {
        found.set(true);
        if (analysis != null) {
            analysis.clearAnalyzer();
        }
        frames.shutdown();
        super.onDestroy();
    }
}
