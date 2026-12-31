package com.pvp.freezetimer;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.os.Build;
import android.os.CountDownTimer;
import android.os.IBinder;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.Locale;

public class OverlayService extends Service {
    private WindowManager windowManager;
    private FrameLayout wrapperView;
    private LinearLayout rootView;
    private TextView statusText, tbText;
    private CountDownTimer freezeTimer, tbTimer;
    private float currentScale = 1.0f;

    @Override
    public void onCreate() {
        super.onCreate();
        startForegroundNotification();

        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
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
        params.y = 200;

        wrapperView = new FrameLayout(this);

        rootView = new LinearLayout(this);
        rootView.setOrientation(LinearLayout.VERTICAL);
        rootView.setBackgroundColor(Color.parseColor("#D9121212"));
        rootView.setPadding(16, 10, 16, 14);
        rootView.setPivotX(0f);
        rootView.setPivotY(0f);

        // Top Bar: Drag + Resize (- / +) + Reset + Close
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView dragHandle = new TextView(this);
        dragHandle.setText("⠿ DRAG  ");
        dragHandle.setTextColor(Color.LTGRAY);
        dragHandle.setTextSize(11);

        TextView shrinkBtn = new TextView(this);
        shrinkBtn.setText(" [ - ] ");
        shrinkBtn.setTextColor(Color.WHITE);
        shrinkBtn.setTextSize(12);
        shrinkBtn.setTypeface(null, Typeface.BOLD);
        shrinkBtn.setOnClickListener(v -> changeScale(-0.15f));

        TextView growBtn = new TextView(this);
        growBtn.setText(" [ + ]  ");
        growBtn.setTextColor(Color.WHITE);
        growBtn.setTextSize(12);
        growBtn.setTypeface(null, Typeface.BOLD);
        growBtn.setOnClickListener(v -> changeScale(0.15f));

        TextView resetBtn = new TextView(this);
        resetBtn.setText("RESET  ");
        resetBtn.setTextColor(Color.CYAN);
        resetBtn.setTextSize(11);
        resetBtn.setOnClickListener(v -> resetTimers());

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

        // Main Status Readout
        statusText = new TextView(this);
        statusText.setText("FREE TO MOVE");
        statusText.setTextColor(Color.GREEN);
        statusText.setTextSize(15);
        statusText.setTypeface(null, Typeface.BOLD);
        rootView.addView(statusText);

        // Self TB Readout
        tbText = new TextView(this);
        tbText.setText("TB: NONE");
        tbText.setTextColor(Color.LTGRAY);
        tbText.setTextSize(11);
        rootView.addView(tbText);

        // Row 1: Common Freezes on You
        LinearLayout row1 = new LinearLayout(this);
        row1.addView(makeBtn("20s", v -> startSelfFreeze(20000)));
        row1.addView(makeBtn("15s", v -> startSelfFreeze(15000)));
        row1.addView(makeBtn("14.4s", v -> startSelfFreeze(14400)));
        row1.addView(makeBtn("7.2s", v -> startSelfFreeze(7200)));
        rootView.addView(row1);

        // Row 2: Self Tele Block Timers
        LinearLayout row2 = new LinearLayout(this);
        row2.addView(makeBtn("TB 5m", v -> startTb(300000)));
        row2.addView(makeBtn("TB 2.5m", v -> startTb(150000)));
        rootView.addView(row2);

        wrapperView.addView(rootView);

        dragHandle.setOnTouchListener(new View.OnTouchListener() {
            private int initX, initY;
            private float touchX, touchY;
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                switch (event.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        initX = params.x;
                        initY = params.y;
                        touchX = event.getRawX();
                        touchY = event.getRawY();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        params.x = initX + (int) (event.getRawX() - touchX);
                        params.y = initY + (int) (event.getRawY() - touchY);
                        windowManager.updateViewLayout(wrapperView, params);
                        return true;
                }
                return false;
            }
        });

        windowManager.addView(wrapperView, params);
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

    private Button makeBtn(String label, View.OnClickListener listener) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(10);
        b.setPadding(10, 4, 10, 4);
        b.setMinimumWidth(0);
        b.setMinimumHeight(0);
        b.setOnClickListener(listener);
        return b;
    }

    private void startSelfFreeze(long durationMs) {
        if (freezeTimer != null) freezeTimer.cancel();
        statusText.setTextColor(Color.parseColor("#FF4444"));
        freezeTimer = new CountDownTimer(durationMs, 100) {
            @Override
            public void onTick(long ms) {
                statusText.setText(String.format(Locale.US, "FROZEN: %.1fs", ms / 1000.0));
            }
            @Override
            public void onFinish() {
                startSelfImmunity();
            }
        }.start();
    }

    private void startSelfImmunity() {
        statusText.setTextColor(Color.parseColor("#00FF88"));
        freezeTimer = new CountDownTimer(3000, 100) {
            @Override
            public void onTick(long ms) {
                statusText.setText(String.format(Locale.US, "MOVE! IMMUNE: %.1fs", ms / 1000.0));
            }
            @Override
            public void onFinish() {
                statusText.setTextColor(Color.GREEN);
                statusText.setText("FREE TO MOVE");
            }
        }.start();
    }

    private void startTb(long durationMs) {
        if (tbTimer != null) tbTimer.cancel();
        tbText.setTextColor(Color.YELLOW);
        tbTimer = new CountDownTimer(durationMs, 1000) {
            @Override
            public void onTick(long ms) {
                long sec = ms / 1000;
                tbText.setText(String.format(Locale.US, "TB: %d:%02d", sec / 60, sec % 60));
            }
            @Override
            public void onFinish() {
                tbText.setTextColor(Color.GREEN);
                tbText.setText("TB: CLEARED");
            }
        }.start();
    }

    private void resetTimers() {
        if (freezeTimer != null) freezeTimer.cancel();
        if (tbTimer != null) tbTimer.cancel();
        statusText.setTextColor(Color.GREEN);
        statusText.setText("FREE TO MOVE");
        tbText.setTextColor(Color.LTGRAY);
        tbText.setText("TB: NONE");
    }

    private void startForegroundNotification() {
        String channelId = "pvp_overlay_channel";
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(channelId, "Self Freeze Timer", NotificationManager.IMPORTANCE_LOW);
            getSystemService(NotificationManager.class).createNotificationChannel(ch);
            Notification notif = new Notification.Builder(this, channelId)
                    .setContentTitle("Self Freeze Timer Active")
                    .setSmallIcon(android.R.drawable.ic_dialog_info)
                    .build();
            startForeground(1, notif);
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        if (freezeTimer != null) freezeTimer.cancel();
        if (tbTimer != null) tbTimer.cancel();
        if (wrapperView != null) windowManager.removeView(wrapperView);
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
