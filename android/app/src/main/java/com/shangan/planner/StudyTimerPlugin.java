package com.shangan.planner;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

@CapacitorPlugin(name = "StudyTimer")
public class StudyTimerPlugin extends Plugin {

    /** 是否能浮在其他应用上层 */
    private boolean canOverlay() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            return Settings.canDrawOverlays(getContext());
        }
        return true;
    }

    @PluginMethod
    public void checkPermission(PluginCall call) {
        JSObject ret = new JSObject();
        ret.put("granted", canOverlay());
        call.resolve(ret);
    }

    @PluginMethod
    public void requestPermission(PluginCall call) {
        if (canOverlay()) {
            JSObject ret = new JSObject();
            ret.put("granted", true);
            call.resolve(ret);
            return;
        }
        boolean opened = false;
        try {
            Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getContext().getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(i);
            opened = true;
        } catch (Exception e) {
            try {
                Intent i2 = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION);
                i2.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                getContext().startActivity(i2);
                opened = true;
            } catch (Exception e2) {
                opened = false;
            }
        }
        if (!opened) {
            call.reject("这个机型不支持直接跳转权限页，请到系统设置里手动打开悬浮窗权限");
            return;
        }
        // 已经跳到系统设置页，用户回来后会再查一次
        JSObject ret = new JSObject();
        ret.put("granted", false);
        ret.put("needUser", true);
        call.resolve(ret);
    }

    @PluginMethod
    public void start(PluginCall call) {
        /* 关键：即使没有悬浮窗权限也要启动服务。
           服务会照常跑前台通知，通知栏里能看到实时时间；胶囊则等授权后再出现。
           早先的写法在这里直接 return，导致没授权时连通知栏计时都没有。 */
        boolean overlay = canOverlay();
        JSObject d = call.getData();
        Intent i = new Intent(getContext(), OverlayService.class);
        i.setAction(OverlayService.ACTION_START);
        i.putExtra("label", d.optString("label", "学习"));
        i.putExtra("typeLabel", d.optString("typeLabel", "学习"));
        i.putExtra("mode", d.optString("mode", "up"));
        i.putExtra("startAt", d.optLong("startAt", System.currentTimeMillis()));
        i.putExtra("targetSec", d.optInt("targetSec", 0));
        i.putExtra("bubble", d.optBoolean("bubble", true));
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                getContext().startForegroundService(i);
            } else {
                getContext().startService(i);
            }
        } catch (Exception e) {
            JSObject ret = new JSObject();
            ret.put("granted", false);
            ret.put("overlay", false);
            ret.put("reason", "startFailed:" + e.getClass().getSimpleName());
            call.resolve(ret);
            return;
        }
        JSObject ret = new JSObject();
        ret.put("granted", true);
        ret.put("overlay", overlay);
        call.resolve(ret);
    }

    /** 计时进行中被系统杀掉后，JS 重建页面时用这个恢复胶囊 */
    @PluginMethod
    public void isRunning(PluginCall call) {
        JSObject ret = new JSObject();
        ret.put("running", OverlayService.isAlive());
        ret.put("overlay", canOverlay());
        call.resolve(ret);
    }

    /** 直接打开系统悬浮窗授权页（计时卡上的常驻开关用） */
    @PluginMethod
    public void openSettings(PluginCall call) {
        requestPermission(call);
    }

    /** 安卓 13+ 要单独给通知权限，否则前台服务那条通知会被系统吞掉 */
    @PluginMethod
    public void requestNotify(PluginCall call) {
        boolean granted = true;
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                granted = getContext().checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                        == android.content.pm.PackageManager.PERMISSION_GRANTED;
                if (!granted && getActivity() != null) {
                    getActivity().requestPermissions(
                            new String[]{"android.permission.POST_NOTIFICATIONS"}, 9001);
                }
            }
        } catch (Exception ignored) {
        }
        JSObject ret = new JSObject();
        ret.put("granted", granted);
        call.resolve(ret);
    }

    @PluginMethod
    public void stop(PluginCall call) {
        try {
            /* 用 stopService 而不是 startService(ACTION_STOP)：
               应用退到后台后再 startService 会被系统拦掉，胶囊就关不干净。 */
            getContext().stopService(new Intent(getContext(), OverlayService.class));
        } catch (Exception ignored) {
        }
        call.resolve(new JSObject());
    }

    /** 只震动，不出声 */
    @PluginMethod
    public void vibrate(PluginCall call) {
        String kind = call.getData().optString("kind", "tap");
        JSObject ret = new JSObject();
        Vibrator v = null;
        try {
            v = pickVibrator(getContext());
        } catch (Exception ignored) {
        }
        if (v == null) {
            ret.put("ok", false);
            ret.put("reason", "noService");
            call.resolve(ret);
            return;
        }
        boolean has = false;
        try {
            has = v.hasVibrator();
        } catch (Exception ignored) {
        }
        if (!has) {
            ret.put("ok", false);
            ret.put("reason", "noVibrator");
            call.resolve(ret);
            return;
        }
        boolean done = "done".equals(kind);
        /* 时长别太短：45ms 放在桌上、装兜里几乎感觉不到，90ms 才稳 */
        long[] pattern = done
                ? new long[]{0, 500, 200, 500, 200, 500}
                : new long[]{0, 90};
        boolean ok = false;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                /* 显式给最大振幅，避免部分 ROM 默认振幅被调得很轻 */
                int[] amps = new int[pattern.length];
                for (int i = 0; i < amps.length; i++) amps[i] = (i % 2 == 1) ? 255 : 0;
                v.vibrate(VibrationEffect.createWaveform(pattern, amps, -1));
            } else {
                v.vibrate(pattern, -1);
            }
            ok = true;
        } catch (Exception e) {
            ret.put("reason", e.getClass().getSimpleName());
        }
        ret.put("ok", ok);
        call.resolve(ret);
    }

    /** 把取 Vibrator 的方式统一起来：安卓 12 以后走 VibratorManager 更可靠 */
    static Vibrator pickVibrator(Context ctx) {
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                android.os.VibratorManager vm =
                        (android.os.VibratorManager) ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
                if (vm != null) return vm.getDefaultVibrator();
            } catch (Exception ignored) {
            }
        }
        return (Vibrator) ctx.getSystemService(Context.VIBRATOR_SERVICE);
    }
}
