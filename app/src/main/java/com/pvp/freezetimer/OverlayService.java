package com.pvp.freezetimer;

import android.annotation.SuppressLint;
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
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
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
    private FrameLayout wrapperView;
    private LinearLayout rootView;
    private TextView statusText;
    private CountDownTimer freezeTimer;
    private Vibrator vibrator;
    private float currentScale = 1.0f;

    private MediaProjection mediaProjection;
    private VirtualDisplay virtualDisplay;
    private ImageReader imageReader;
    private AudioRecord audioRecord;
    private Thread audioThread;
    private volatile boolean isListening = false;

    private Handler mainHandler;
    private int captureWidth, captureHeight, screenDensity;
    private volatile boolean isFrozenOrImmune = false;
    private volatile boolean isVerifying = false;

    private static final long FREEZE_DURATION_MS = 19400;
    private static final long VERIFY_DELAY_MS = 750;
    private static final int CENTER_CHECK_SIZE = 180;

    @Override
    public void onCreate() {
        super.onCreate();
        mainHandler = new Handler(Looper.getMainLooper());
        startForegroundNotification();
        setupVibrator();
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
                setupScreenSnapshotter();
                startAudioWatcher();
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
        header.addView(resetBtn);
        header.addView(closeBtn);
        rootView.addView(header);

        statusText = new TextView(this);
        statusText.setText("AUDIO: WATCHING");
        statusText.setTextColor(Color.GREEN);
        statusText.setTextSize(15);
        statusText.setTypeface(null, Typeface.BOLD);
        statusText.setPadding(0, 6, 0, 2);
        statusText.setOnClickListener(v -> startConfirmedTimer());
        rootView.addView(statusText);

        wrapperView.addView(rootView);
        attachDrag(dragHandle, wrapperView, params);
        windowManager.addView(wrapperView, params);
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

    private void setupScreenSnapshotter() {
        DisplayMetrics m = getCurrentMetrics();
        captureWidth = m.widthPixels;
        captureHeight = m.heightPixels;
        imageReader = ImageReader.newInstance(captureWidth, captureHeight, PixelFormat.RGBA_8888, 2);
        virtualDisplay = mediaProjection.createVirtualDisplay(
                "SelfFreezeVerifier",
                captureWidth, captureHeight, screenDensity,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader.getSurface(), null, null);
    }

    @SuppressLint("MissingPermission")
    private void startAudioWatcher() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            statusText.setText("REQUIRES ANDROID 10+");
            return;
        }

        AudioPlaybackCaptureConfiguration config =
                new AudioPlaybackCaptureConfiguration.Builder(mediaProjection)
                        .addMatchingUsage(AudioAttributes.USAGE_GAME)
                        .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                        .build();

        int sampleRate = 22050;
        int bufferSize = AudioRecord.getMinBufferSize(
                sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);

        audioRecord = new AudioRecord.Builder()
                .setAudioFormat(new AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .build())
                .setBufferSizeInBytes(bufferSize * 2)
                .setAudioPlaybackCaptureConfig(config)
                .build();

        audioRecord.startRecording();
        isListening = true;

        audioThread = new Thread(() -> {
            short[] buffer = new short[1024];
            while (isListening) {
                int read = audioRecord.read(buffer, 0, buffer.length);
                if (read > 0 && !isFrozenOrImmune && !isVerifying) {
                    if (isBarrageAudioSignature(buffer, read)) {
                        mainHandler.post(this::triggerSpeculativeFreeze);
                    }
                }
            }
        });
        audioThread.start();
    }

    private boolean isBarrageAudioSignature(short[] samples, int count) {
        double energy = 0;
        int zeroCrossings = 0;
        for (int i = 1; i < count; i++) {
            double s = samples[i] / 32768.0;
            energy += s * s;
            if ((samples[i] > 0 && samples[i - 1] <= 0) || (samples[i] < 0 && samples[i - 1] >= 0)) {
                zeroCrossings++;
            }
        }
        double rms = Math.sqrt(energy / count);
        double zcr = (double) zeroCrossings / count;
        return rms > 0.04 && zcr > 0.32;
    }

    private void triggerSpeculativeFreeze() {
        if (isFrozenOrImmune || isVerifying) return;
        isVerifying = true;
        isFrozenOrImmune = true;

        startCountdown(FREEZE_DURATION_MS, true);

        mainHandler.postDelayed(() -> {
            if (!isVerifying) return;
            isVerifying = false;
            if (!isIceOnCenterCharacter()) {
                resetTimer();
            } else {
                buzzTap();
                statusText.setTextColor(Color.parseColor("#FF4444"));
            }
        }, VERIFY_DELAY_MS);
    }

    private void startConfirmedTimer() {
        isVerifying = false;
        isFrozenOrImmune = true;
        buzzTap();
        startCountdown(FREEZE_DURATION_MS, false);
    }

    private void startCountdown(long durationMs, boolean isSpeculative) {
        if (freezeTimer != null) freezeTimer.cancel();
        statusText.setTextColor(Color.parseColor(isSpeculative ? "#FFAA00" : "#FF4444"));

        freezeTimer = new CountDownTimer(durationMs, 100) {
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

    private boolean isIceOnCenterCharacter() {
        if (imageReader == null) return true;
        DisplayMetrics m = getCurrentMetrics();
        if (m.widthPixels != captureWidth || m.heightPixels != captureHeight) {
            rebuildCaptureIfRotated(m.widthPixels, m.heightPixels);
            return true;
        }

        Image image = null;
        try {
            image = imageReader.acquireLatestImage();
            if (image == null) return true;

            Image.Plane[] planes = image.getPlanes();
            ByteBuffer buffer = planes[0].getBuffer();
            int pixelStride = planes[0].getPixelStride();
            int rowStride = planes[0].getRowStride();

            int startX = (captureWidth / 2) - (CENTER_CHECK_SIZE / 2);
            int startY = (captureHeight / 2) - (CENTER_CHECK_SIZE / 2);
            int endX = startX + CENTER_CHECK_SIZE;
            int endY = startY + CENTER_CHECK_SIZE;

            int icePixels = 0;
            for (int y = startY; y < endY; y += 2) {
                int rowOffset = y * rowStride;
                for (int x = startX; x < endX; x += 2) {
                    int idx = rowOffset + (x * pixelStride);
                    int r = buffer.get(idx) & 0xFF;
                    int g = buffer.get(idx + 1) & 0xFF;
                    int b = buffer.get(idx + 2) & 0xFF;

                    if (r > 165 && g > 170 && b > 175 && b >= r && (b - r) < 40 && Math.abs(r - g) < 20) {
                        icePixels++;
                    }
                }
            }
            return icePixels >= 140;
        } catch (Exception e) {
            return true;
        } finally {
            if (image != null) image.close();
        }
    }

    private void rebuildCaptureIfRotated(int curW, int curH) {
        if (virtualDisplay != null) virtualDisplay.release();
        if (imageReader != null) imageReader.close();
        captureWidth = curW;
        captureHeight = curH;
        imageReader = ImageReader.newInstance(captureWidth, captureHeight, PixelFormat.RGBA_8888, 2);
        virtualDisplay = mediaProjection.createVirtualDisplay(
                "SelfFreezeVerifier",
                captureWidth, captureHeight, screenDensity,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader.getSurface(), null, null);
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
                resetTimer();
            }
        }.start();
    }

    private void resetTimer() {
        if (freezeTimer != null) freezeTimer.cancel();
        isVerifying = false;
        isFrozenOrImmune = false;
        statusText.setTextColor(Color.GREEN);
        statusText.setText("AUDIO: WATCHING");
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

    private void startForegroundNotification() {
        String channelId = "pvp_overlay_channel";
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(channelId, "Auto Freeze Timer", NotificationManager.IMPORTANCE_LOW);
            getSystemService(NotificationManager.class).createNotificationChannel(ch);
            Notification notif = new Notification.Builder(this, channelId)
                    .setContentTitle("Tick-Synced Freeze Watcher Active")
                    .setSmallIcon(android.R.drawable.ic_dialog_info)
                    .build();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(1, notif,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION | ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
            } else {
                startForeground(1, notif);
            }
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        isListening = false;
        if (audioThread != null) audioThread.interrupt();
        if (audioRecord != null) {
            try { audioRecord.stop(); } catch (Exception ignored) {}
            audioRecord.release();
        }
        if (mainHandler != null) mainHandler.removeCallbacksAndMessages(null);
        if (freezeTimer != null) freezeTimer.cancel();
        if (virtualDisplay != null) virtualDisplay.release();
        if (imageReader != null) imageReader.close();
        if (mediaProjection != null) mediaProjection.stop();
        if (wrapperView != null) windowManager.removeView(wrapperView);
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
