package com.pvp.freezetimer;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.CountDownTimer;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.nio.ByteBuffer;
import java.util.Locale;

public class OverlayService extends Service {
    private WindowManager windowManager;
    private FrameLayout wrapperView, scanBoxView;
    private LinearLayout rootView;
    private TextView statusText, lockBtn;
    private CountDownTimer freezeTimer;
    private Vibrator vibrator;
    private float currentScale = 1.0f;

    private MediaProjection mediaProjection;
    private VirtualDisplay virtualDisplay;
    private ImageReader imageReader;
    private Handler scanHandler;
    private int captureWidth, captureHeight, screenDensity;
    private boolean isFrozenOrImmune = false;
    private boolean isBoxLocked = false;
    private int consecutiveHits = 0;
    private float baselineCount = -1f;

    private static final int BOX_SIZE = 220;
    private WindowManager.LayoutParams scanParams;

    @Override
    public void onCreate() {
        super.onCreate();
        startForegroundNotification();
        setupVibrator();
        scanHandler = new Handler(Looper.getMainLooper());
        setupOverlayUI();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && intent.hasExtra("data")) {
            int resultCode = intent.getIntExtra("resultCode", Activity.RESULT_CANCELED);
            Intent data = intent.getParcelableExtra("data");
            MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            mediaProjection = mpm.getMediaProjection(resultCode, data);
            if (mediaProjection != null) {
                startScreenCapture();
            }
        }
        return START_NOT_STICKY;
    }

    private DisplayMetrics getCurrentMetrics() {
        DisplayMetrics metrics = new DisplayMetrics();
        windowManager.getDefaultDisplay().getRealMetrics(metrics);
        return metrics;
    }

    private void setupOverlayUI() {
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        DisplayMetrics metrics = getCurrentMetrics();
        screenDensity = metrics.densityDpi;

        int layoutFlag = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;

        // 1. Main Timer Pill
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                layoutFlag,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.START;
        params.x = 50;
        params.y = 80;

        wrapperView = new FrameLayout(this);
        rootView = new LinearLayout(this);
        rootView.setOrientation(LinearLayout.VERTICAL);
        rootView.setBackgroundColor(Color.parseColor("#CC121212"));
        rootView.setPadding(18, 10, 18, 14);
        rootView.setPivotX(0f);
        rootView.setPivotY(0f);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView dragHandle = new TextView(this);
        dragHandle.setText("⠿  ");
        dragHandle.setTextColor(Color.LTGRAY);
        dragHandle.setTextSize(13);

        TextView shrinkBtn = new TextView(this);
        shrinkBtn.setText("[-] ");
        shrinkBtn.setTextColor(Color.WHITE);
        shrinkBtn.setTextSize(12);
        shrinkBtn.setTypeface(null, Typeface.BOLD);
        shrinkBtn.setOnClickListener(v -> changeScale(-0.15f));

        TextView growBtn = new TextView(this);
        growBtn.setText("[+]  ");
        growBtn.setTextColor(Color.WHITE);
        growBtn.setTextSize(12);
        growBtn.setTypeface(null, Typeface.BOLD);
        growBtn.setOnClickListener(v -> changeScale(0.15f));

        lockBtn = new TextView(this);
        lockBtn.setText("LOCK  ");
        lockBtn.setTextColor(Color.YELLOW);
        lockBtn.setTextSize(11);
        lockBtn.setTypeface(null, Typeface.BOLD);
        lockBtn.setOnClickListener(v -> toggleLockBox());

        TextView resetBtn = new TextView(this);
        resetBtn.setText("↺  ");
        resetBtn.setTextColor(Color.CYAN);
        resetBtn.setTextSize(13);
        resetBtn.setOnClickListener(v -> resetTimer());

        TextView closeBtn = new TextView(this);
        closeBtn.setText("✕");
        closeBtn.setTextColor(Color.RED);
        closeBtn.setTextSize(13);
        closeBtn.setOnClickListener(v -> stopSelf());

        header.addView(dragHandle);
        header.addView(shrinkBtn);
        header.addView(growBtn);
        header.addView(lockBtn);
        header.addView(resetBtn);
        header.addView(closeBtn);
        rootView.addView(header);

        statusText = new TextView(this);
        statusText.setText("WATCHING [0]");
        statusText.setTextColor(Color.GREEN);
        statusText.setTextSize(15);
        statusText.setTypeface(null, Typeface.BOLD);
        statusText.setPadding(0, 6, 0, 2);
        statusText.setOnClickListener(v -> startBarrageTimer());
        rootView.addView(statusText);

        wrapperView.addView(rootView);
        attachDrag(dragHandle, wrapperView, params);
        windowManager.addView(wrapperView, params);

        // 2. Scan Box (220x220 px)
        scanParams = new WindowManager.LayoutParams(
                BOX_SIZE,
                BOX_SIZE,
                layoutFlag,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
        scanParams.gravity = Gravity.TOP | Gravity.START;
        scanParams.x = (metrics.widthPixels / 2) - (BOX_SIZE / 2);
        scanParams.y = (metrics.heightPixels / 2) - (BOX_SIZE / 2);

        scanBoxView = new FrameLayout(this);
        GradientDrawable border = new GradientDrawable();
        border.setColor(Color.parseColor("#1100FFFF"));
        border.setStroke(4, Color.parseColor("#AA00FFFF"));
        scanBoxView.setBackground(border);

        attachDrag(scanBoxView, scanBoxView, scanParams);
        windowManager.addView(scanBoxView, scanParams);
    }

    private void toggleLockBox() {
        isBoxLocked = !isBoxLocked;
        baselineCount = -1f; // Reset baseline when locking into final position
        if (isBoxLocked) {
            scanParams.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            scanBoxView.setVisibility(View.INVISIBLE);
            lockBtn.setText("EDIT  ");
            lockBtn.setTextColor(Color.LTGRAY);
        } else {
            scanParams.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
            scanBoxView.setVisibility(View.VISIBLE);
            lockBtn.setText("LOCK  ");
            lockBtn.setTextColor(Color.YELLOW);
        }
        windowManager.updateViewLayout(scanBoxView, scanParams);
    }

    private void attachDrag(View handle, View targetView, WindowManager.LayoutParams lp) {
        handle.setOnTouchListener(new View.OnTouchListener() {
            private int initX, initY;
            private float touchX, touchY;
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                DisplayMetrics m = getCurrentMetrics();
                switch (event.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        initX = lp.x;
                        initY = lp.y;
                        touchX = event.getRawX();
                        touchY = event.getRawY();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        int maxW = Math.max(0, m.widthPixels - targetView.getWidth());
                        int maxH = Math.max(0, m.heightPixels - targetView.getHeight());
                        lp.x = Math.max(0, Math.min(maxW, initX + (int) (event.getRawX() - touchX)));
                        lp.y = Math.max(0, Math.min(maxH, initY + (int) (event.getRawY() - touchY)));
                        windowManager.updateViewLayout(targetView, lp);
                        return true;
                }
                return false;
            }
        });
    }

    private void startScreenCapture() {
        DisplayMetrics m = getCurrentMetrics();
        captureWidth = m.widthPixels;
        captureHeight = m.heightPixels;
        imageReader = ImageReader.newInstance(captureWidth, captureHeight, PixelFormat.RGBA_8888, 2);
        virtualDisplay = mediaProjection.createVirtualDisplay(
                "IceBlockWatcher",
                captureWidth, captureHeight, screenDensity,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader.getSurface(), null, null);
        scanHandler.postDelayed(scanRunnable, 300);
    }

    private void rebuildCaptureIfRotated(int curW, int curH) {
        if (virtualDisplay != null) virtualDisplay.release();
        if (imageReader != null) imageReader.close();
        captureWidth = curW;
        captureHeight = curH;
        baselineCount = -1f;
        imageReader = ImageReader.newInstance(captureWidth, captureHeight, PixelFormat.RGBA_8888, 2);
        virtualDisplay = mediaProjection.createVirtualDisplay(
                "IceBlockWatcher",
                captureWidth, captureHeight, screenDensity,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader.getSurface(), null, null);
    }

    private final Runnable scanRunnable = new Runnable() {
        @Override
        public void run() {
            if (!isFrozenOrImmune && imageReader != null && mediaProjection != null) {
                DisplayMetrics m = getCurrentMetrics();
                if (m.widthPixels != captureWidth || m.heightPixels != captureHeight) {
                    rebuildCaptureIfRotated(m.widthPixels, m.heightPixels);
                } else {
                    detectIcePixels();
                }
            }
            scanHandler.postDelayed(this, 120);
        }
    };

    private void detectIcePixels() {
        Image image = null;
        try {
            image = imageReader.acquireLatestImage();
            if (image == null) return;

            Image.Plane[] planes = image.getPlanes();
            ByteBuffer buffer = planes[0].getBuffer();
            int pixelStride = planes[0].getPixelStride();
            int rowStride = planes[0].getRowStride();

            int startX = Math.max(0, Math.min(captureWidth - BOX_SIZE, scanParams.x));
            int startY = Math.max(0, Math.min(captureHeight - BOX_SIZE, scanParams.y));
            int endX = startX + BOX_SIZE;
            int endY = startY + BOX_SIZE;

            int icePixelCount = 0;
            for (int y = startY; y < endY; y += 3) {
                int rowOffset = y * rowStride;
                for (int x = startX; x < endX; x += 3) {
                    int idx = rowOffset + (x * pixelStride);
                    int r = buffer.get(idx) & 0xFF;
                    int g = buffer.get(idx + 1) & 0xFF;
                    int b = buffer.get(idx + 2) & 0xFF;

                    // Bright silver-white Ice Barrage cube signature
                    if (r > 165 && g > 170 && b > 175 && b >= r && (b - r) < 40 && Math.abs(r - g) < 20) {
                        icePixelCount++;
                    }
                }
            }

            // Initialize or smoothly adapt normal ground/character baseline
            if (baselineCount < 0) {
                baselineCount = icePixelCount;
            }

            int spike = Math.round(icePixelCount - baselineCount);

            if (!isBoxLocked) {
                statusText.setText("BASE:" + Math.round(baselineCount) + " +" + Math.max(0, spike));
            } else {
                statusText.setText("AUTO: WATCHING");
            }

            // Only trigger on a sudden jump of +180 silver-white pixels above normal background
            if (spike >= 180) {
                consecutiveHits++;
                if (consecutiveHits >= 2) {
                    consecutiveHits = 0;
                    startBarrageTimer();
                }
            } else {
                consecutiveHits = 0;
                // Gradually adapt baseline to moving terrain when not spiking
                baselineCount = (baselineCount * 0.85f) + (icePixelCount * 0.15f);
            }
        } catch (Exception ignored) {
        } finally {
            if (image != null) image.close();
        }
    }

    private void setupVibrator() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            VibratorManager vm = (VibratorManager) getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
            if (vm != null) vibrator = vm.getDefaultVibrator();
        } else {
            vibrator = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
        }
    }

    private void buzzTap() {
        if (vibrator == null || !vibrator.hasVibrator()) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator.vibrate(VibrationEffect.createOneShot(45, VibrationEffect.DEFAULT_AMPLITUDE));
        } else {
            vibrator.vibrate(45);
        }
    }

    private void buzzUnfreeze() {
        if (vibrator == null || !vibrator.hasVibrator()) return;
        long[] pattern = {0, 140, 70, 140};
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1));
        } else {
            vibrator.vibrate(pattern, -1);
        }
    }

    private void changeScale(float delta) {
        currentScale = Math.max(0.55f, Math.min(1.6f, currentScale + delta));
        rootView.setScaleX(currentScale);
        rootView.setScaleY(currentScale);

        int scaledWidth = Math.round(rootView.getWidth() * currentScale);
        int scaledHeight = Math.round(rootView.getHeight() * currentScale);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) rootView.getLayoutParams();
        lp.width = rootView.getWidth();
        lp.height = rootView.getHeight();
        rootView.setLayoutParams(lp);

        WindowManager.LayoutParams winParams = (WindowManager.LayoutParams) wrapperView.getLayoutParams();
        winParams.width = scaledWidth;
        winParams.height = scaledHeight;
        windowManager.updateViewLayout(wrapperView, winParams);
    }

    private void startBarrageTimer() {
        if (freezeTimer != null) freezeTimer.cancel();
        isFrozenOrImmune = true;
        buzzTap();
        statusText.setTextColor(Color.parseColor("#FF4444"));
        freezeTimer = new CountDownTimer(20000, 100) {
            @Override
            public void onTick(long ms) {
                statusText.setText(String.format(Locale.US, "FROZEN: %.1fs", ms / 1000.0));
            }
            @Override
            public void onFinish() {
                buzzUnfreeze();
                startImmunityTimer();
            }
        }.start();
    }

    private void startImmunityTimer() {
        statusText.setTextColor(Color.parseColor("#00FF88"));
        freezeTimer = new CountDownTimer(3000, 100) {
            @Override
            public void onTick(long ms) {
                statusText.setText(String.format(Locale.US, "MOVE: %.1fs", ms / 1000.0));
            }
            @Override
            public void onFinish() {
                isFrozenOrImmune = false;
                baselineCount = -1f;
                statusText.setTextColor(Color.GREEN);
                statusText.setText("AUTO: WATCHING");
            }
        }.start();
    }

    private void resetTimer() {
        if (freezeTimer != null) freezeTimer.cancel();
        isFrozenOrImmune = false;
        consecutiveHits = 0;
        baselineCount = -1f;
        statusText.setTextColor(Color.GREEN);
        statusText.setText("AUTO: WATCHING");
    }

    private void startForegroundNotification() {
        String channelId = "pvp_overlay_channel";
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(channelId, "Auto Barrage Timer", NotificationManager.IMPORTANCE_LOW);
            getSystemService(NotificationManager.class).createNotificationChannel(ch);
            Notification notif = new Notification.Builder(this, channelId)
                    .setContentTitle("Auto 20s Barrage Watcher Active")
                    .setSmallIcon(android.R.drawable.ic_dialog_info)
                    .build();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(1, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
            } else {
                startForeground(1, notif);
            }
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        if (scanHandler != null) scanHandler.removeCallbacks(scanRunnable);
        if (freezeTimer != null) freezeTimer.cancel();
        if (virtualDisplay != null) virtualDisplay.release();
        if (imageReader != null) imageReader.close();
        if (mediaProjection != null) mediaProjection.stop();
        if (wrapperView != null) windowManager.removeView(wrapperView);
        if (scanBoxView != null) windowManager.removeView(scanBoxView);
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
