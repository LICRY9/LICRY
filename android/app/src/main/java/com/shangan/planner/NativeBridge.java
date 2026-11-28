package com.shangan.planner;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Vibrator;
import android.provider.Settings;
import android.webkit.JavascriptInterface;

import org.json.JSONObject;

/**
 * 直接挂在 WebView 上的原生接口，不经过 Capacitor 的插件系统。
 *
 * 为什么不用 StudyTimerPlugin：Capacitor 的插件需要在 capacitor.plugins.json 里登记，
 * 而那份文件是由 cap sync 扫描 node_modules 里的 npm 包自动生成的。
 * 手写的 Java 类没有对应 npm 包，扫不到，于是 JS 侧永远拿不到桥。
 * 这里用 addJavascriptInterface 直接把方法暴露给页面，简单且不受那套机制影响。
 *
 * 所有方法都是同步的，异常一律吞掉并返回可读结果——@JavascriptInterface 里抛异常会让 WebView 崩。
 */
public class NativeBridge {

    private final MainActivity activity;
    private final Context ctx;

    NativeBridge(MainActivity activity) {
        this.activity = activity;
        this.ctx = activity.getApplicationContext();
    }

    /* ---------- 查询 ---------- */

    /** 页面一加载就调，用来判断原生这一侧通没通 */
    @JavascriptInterface
    public String status() {
        try {
            JSONObject o = new JSONObject();
            o.put("ok", true);
            o.put("overlay", canOverlay());
            o.put("running", OverlayService.isAlive());
            o.put("sdk", Build.VERSION.SDK_INT);
            o.put("vibrator", hasVibrator());
            return o.toString();
        } catch (Exception e) {
            return "{\"ok\":false}";
        }
    }

    @JavascriptInterface
    public boolean hasOverlay() {
        return canOverlay();
    }

    @JavascriptInterface
    public boolean hasVibrator() {
        try {
            Vibrator v = StudyTimerPlugin.pickVibrator(ctx);
            return v != null && v.hasVibrator();
        } catch (Exception e) {
            return false;
        }
    }

    @JavascriptInterface
    public boolean isRunning() {
        return OverlayService.isAlive();
    }

    /* ---------- 权限 ---------- */

    @JavascriptInterface
    public void openOverlaySettings() {
        try {
            Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + ctx.getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
        } catch (Exception e) {
            try {
                Intent i2 = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION);
                i2.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i2);
            } catch (Exception ignored) {
            }
        }
    }

    /** 安卓 13+ 通知权限只能由 Activity 申请，这里回到 MainActivity 代劳 */
    @JavascriptInterface
    public void requestNotify() {
        try {
            activity.askNotificationPermission();
        } catch (Exception ignored) {
        }
    }

    /* ---------- 计时服务 ---------- */

    /**
     * 启动前台服务。入参是 JSON 字符串，字段：label / typeLabel / mode / startAt / targetSec / bubble
     * 返回 "ok" 或错误说明。
     */
    @JavascriptInterface
    public String start(String json) {
        try {
            JSONObject d = new JSONObject(json == null ? "{}" : json);
            Intent i = new Intent(ctx, OverlayService.class);
            i.setAction(OverlayService.ACTION_START);
            i.putExtra("label", d.optString("label", "学习"));
            i.putExtra("typeLabel", d.optString("typeLabel", "学习"));
            i.putExtra("mode", d.optString("mode", "up"));
            long startAt = d.optLong("startAt", 0L);
            i.putExtra("startAt", startAt > 0 ? startAt : System.currentTimeMillis());
            i.putExtra("targetSec", d.optInt("targetSec", 0));
            i.putExtra("bubble", d.optBoolean("bubble", true));
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ctx.startForegroundService(i);
            } else {
                ctx.startService(i);
            }
            return "ok";
        } catch (Exception e) {
            return "fail:" + e.getClass().getSimpleName();
        }
    }

    @JavascriptInterface
    public String stop() {
        try {
            ctx.stopService(new Intent(ctx, OverlayService.class));
            return "ok";
        } catch (Exception e) {
            return "fail:" + e.getClass().getSimpleName();
        }
    }

    /* ---------- 震动 ---------- */

    @JavascriptInterface
    public String vibrate(String kind) {
        try {
            Vibrator v = StudyTimerPlugin.pickVibrator(ctx);
            if (v == null) return "noService";
            if (!v.hasVibrator()) return "noVibrator";
            boolean done = "done".equals(kind);
            long[] pattern = done
                    ? new long[]{0, 500, 200, 500, 200, 500}
                    : new long[]{0, 90};
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                int[] amps = new int[pattern.length];
                for (int k = 0; k < amps.length; k++) amps[k] = (k % 2 == 1) ? 255 : 0;
                v.vibrate(android.os.VibrationEffect.createWaveform(pattern, amps, -1));
            } else {
                v.vibrate(pattern, -1);
            }
            return "ok";
        } catch (Exception e) {
            return "fail:" + e.getClass().getSimpleName();
        }
    }

    private boolean canOverlay() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                return Settings.canDrawOverlays(ctx);
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
