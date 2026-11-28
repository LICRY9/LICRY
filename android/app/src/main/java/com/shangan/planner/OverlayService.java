package com.shangan.planner;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.app.NotificationCompat;

/**
 * 前台服务：负责那颗胶囊悬浮窗，以及通知栏里的实时计时。
 * 计时完全由原生侧按 startAt 自行推算，WebView 被挂起也不影响显示。
 */
public class OverlayService extends Service {

    public static final String ACTION_START = "com.shangan.planner.action.START";
    public static final String ACTION_STOP = "com.shangan.planner.action.STOP";

    private static final String CHANNEL_ID = "study_timer";
    private static final int NOTIF_ID = 4301;

    private WindowManager wm;
    private LinearLayout bubble;
    private TextView tvName;
    private TextView tvTime;
    private WindowManager.LayoutParams params;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private Runnable ticker;

    private long startAt = 0;
    private int targetSec = 0;
    private String mode = "up";
    private String label = "学习";
    private String typeLabel = "学习";
    private boolean fired = false;
    private boolean bubbleWanted = true;

    /* 让 JS 侧能问一句"服务还活着吗"，页面被重建后据此恢复胶囊 */
    private static volatile boolean alive = false;

    public static boolean isAlive() {
        return alive;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        alive = true;
        wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        createChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            shutdown();
            return START_NOT_STICKY;
        }

        if (intent != null) {
            String l = intent.getStringExtra("label");
            if (l != null && l.length() > 0) label = l;
            String t = intent.getStringExtra("typeLabel");
            if (t != null && t.length() > 0) typeLabel = t;
            String m = intent.getStringExtra("mode");
            if (m != null && m.length() > 0) mode = m;
            long s = intent.getLongExtra("startAt", 0L);
            startAt = s > 0 ? s : System.currentTimeMillis();
            targetSec = intent.getIntExtra("targetSec", 0);
            bubbleWanted = intent.getBooleanExtra("bubble", true);
            fired = false;
        }

        Notification n = buildNotification(displayText());
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(NOTIF_ID, n);
            }
        } catch (Exception e) {
            // 极端情况下前台服务被系统拒绝，至少保留悬浮窗能力
        }

        showBubble();
        startTicking();
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        alive = false;
        stopTicking();
        removeBubble();
        super.onDestroy();
    }

    /* ---------- 计时 ---------- */

    private void startTicking() {
        stopTicking();
        ticker = new Runnable() {
            @Override
            public void run() {
                update();
                handler.postDelayed(this, 1000);
            }
        };
        handler.post(ticker);
    }

    private void stopTicking() {
        if (ticker != null) {
            handler.removeCallbacks(ticker);
            ticker = null;
        }
    }

    private long elapsedSec() {
        return Math.max(0, (System.currentTimeMillis() - startAt) / 1000);
    }

    private String displayText() {
        long el = elapsedSec();
        if ("up".equals(mode) || targetSec <= 0) return clock(el);
        long left = targetSec - el;
        return clock(left > 0 ? left : 0);
    }

    private void update() {
        long el = elapsedSec();
        String text;
        if ("up".equals(mode) || targetSec <= 0) {
            text = clock(el);
        } else {
            long left = targetSec - el;
            if (left <= 0) {
                text = clock(0);
                if (!fired) {
                    fired = true;
                    buzz();
                }
            } else {
                text = clock(left);
            }
        }
        if (tvTime != null) tvTime.setText(text);
        updateNotification(text);
    }

    private String clock(long sec) {
        if (sec < 0) sec = 0;
        long h = sec / 3600;
        long m = (sec % 3600) / 60;
        long s = sec % 60;
        if (h > 0) return String.format("%d:%02d:%02d", h, m, s);
        return String.format("%02d:%02d", m, s);
    }

    private void buzz() {
        try {
            Vibrator v = StudyTimerPlugin.pickVibrator(this);
            if (v == null || !v.hasVibrator()) return;
            long[] pattern = new long[]{0, 500, 200, 500, 200, 500};
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                int[] amps = new int[pattern.length];
                for (int i = 0; i < amps.length; i++) amps[i] = (i % 2 == 1) ? 255 : 0;
                v.vibrate(VibrationEffect.createWaveform(pattern, amps, -1));
            } else {
                v.vibrate(pattern, -1);
            }
        } catch (Exception ignored) {
        }
    }

    /* ---------- 悬浮窗 ---------- */

    private boolean canOverlay() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            return Settings.canDrawOverlays(this);
        }
        return true;
    }

    private void showBubble() {
        if (!bubbleWanted) { removeBubble(); return; }
        if (!canOverlay()) return;
        if (bubble != null) {
            if (tvName != null) tvName.setText(label);
            if (tvTime != null) tvTime.setText(displayText());
            return;
        }
        buildBubble();
        try {
            wm.addView(bubble, params);
        } catch (Exception e) {
            bubble = null;
        }
    }

    private void removeBubble() {
        if (bubble != null && wm != null) {
            try {
                wm.removeView(bubble);
            } catch (Exception ignored) {
            }
        }
        bubble = null;
        tvTime = null;
        tvName = null;
    }

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private void buildBubble() {
        bubble = new LinearLayout(this);
        bubble.setOrientation(LinearLayout.HORIZONTAL);
        bubble.setGravity(Gravity.CENTER_VERTICAL);
        bubble.setPadding(dp(14), dp(9), dp(17), dp(9));

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xF22E4A38);
        bg.setCornerRadius(dp(22));
        bg.setStroke(dp(1), 0x3DF2EDE0);
        bubble.setBackground(bg);

        View dot = new View(this);
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dotBg.setColor(0xFFD8A949);
        dot.setBackground(dotBg);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(6), dp(6));
        dotLp.rightMargin = dp(9);
        bubble.addView(dot, dotLp);

        tvName = new TextView(this);
        tvName.setTextColor(0xFFB9CBBE);
        tvName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tvName.setText(label);
        bubble.addView(tvName);

        tvTime = new TextView(this);
        tvTime.setTextColor(0xFFF3EBD6);
        tvTime.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        tvTime.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        tvTime.setMinWidth(dp(60));
        tvTime.setGravity(Gravity.CENTER);
        tvTime.setText(displayText());
        LinearLayout.LayoutParams timeLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        timeLp.leftMargin = dp(11);
        bubble.addView(tvTime, timeLp);

        int type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;

        params = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.START;
        params.x = dp(12);
        params.y = dp(72);

        bubble.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY;
            int originX, originY;
            boolean moved;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = e.getRawX();
                        downY = e.getRawY();
                        originX = params.x;
                        originY = params.y;
                        moved = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float dx = e.getRawX() - downX;
                        float dy = e.getRawY() - downY;
                        if (Math.abs(dx) > 8 || Math.abs(dy) > 8) moved = true;
                        params.x = originX + (int) dx;
                        params.y = originY + (int) dy;
                        try {
                            wm.updateViewLayout(bubble, params);
                        } catch (Exception ignored) {
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (!moved) openApp();
                        return true;
                    default:
                        return false;
                }
            }
        });
    }

    private void openApp() {
        try {
            Intent i = new Intent(this, MainActivity.class);
            i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(i);
        } catch (Exception ignored) {
        }
    }

    /* ---------- 通知 ---------- */

    private void createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "学习计时",
                NotificationManager.IMPORTANCE_LOW);
        ch.setSound(null, null);
        ch.enableVibration(false);
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
    }

    private PendingIntent contentIntent() {
        Intent i = new Intent(this, MainActivity.class);
        i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getActivity(this, 0, i, flags);
    }

    private Notification buildNotification(String text) {
        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle(label + " · " + typeLabel)
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setContentIntent(contentIntent())
                .build();
    }

    private void updateNotification(String text) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTIF_ID, buildNotification(text));
        } catch (Exception ignored) {
        }
    }

    /* ---------- 收尾 ---------- */

    private void shutdown() {
        alive = false;
        stopTicking();
        removeBubble();
        try {
            if (Build.VERSION.SDK_INT >= 24) {
                stopForeground(Service.STOP_FOREGROUND_REMOVE);
            } else {
                stopForeground(true);
            }
        } catch (Exception ignored) {
        }
        stopSelf();
    }
}
