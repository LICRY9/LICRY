package com.shangan.planner;

import android.content.Context;
import android.media.AudioAttributes;
import android.os.Build;
import android.os.VibrationAttributes;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.provider.Settings;

/**
 * 震动统一入口。
 *
 * 为什么单独抽出来：v1.5 里 start/悬浮窗都通了，单震动还是没感觉，问题出在调用方式上。
 * 安卓 12 以后，vibrate() 不带属性时默认按「触感反馈」处理，
 * 而系统里的「触感反馈」开关一关、或者震动强度拉到最低，这条通道的强度就是 0——
 * 方法不报错、hasVibrator() 也返回 true，但马达一下都不动。
 *
 * 所以这里改成按「闹钟」类别去震动：闹钟类走的是独立的一档强度，
 * 基本不受触感反馈开关和强度滑块影响，静音模式也不会被吃掉。
 * 一级不行再退一级，最后再退到最朴素的长震，确保至少有一条路能震出来。
 */
public final class Vib {

    private Vib() {
    }

    /** 最近一次震动用的策略，用来在页面上显示，方便判断到底卡在哪一步 */
    private static volatile String lastPath = "";

    public static String lastPath() {
        return lastPath;
    }

    /**
     * @param kind tap（一下） / done（三下，倒计时结束） / long（连震三秒，自检用）
     * @return ok:xxx 或 fail:xxx，永不抛异常
     */
    public static String buzz(Context ctx, String kind) {
        if (ctx == null) return "fail:noContext";
        boolean longTest = "long".equals(kind);
        boolean done = "done".equals(kind) || longTest;

        long[] pattern = longTest
                ? new long[]{0, 1500, 300, 1500}
                : done
                    ? new long[]{0, 450, 180, 450, 180, 450}
                    : new long[]{0, 120};

        Vibrator v = pick(ctx);
        if (v == null) {
            lastPath = "noService";
            return "noService";
        }
        try {
            if (!v.hasVibrator()) {
                lastPath = "noVibrator";
                return "noVibrator";
            }
        } catch (Exception e) {
            lastPath = "fail:hasVibrator";
            return "fail:hasVibrator";
        }

        VibrationEffect eff = buildEffect(v, pattern, done || longTest);

        /* 一级：安卓 13+ 直接声明用途为闹钟 */
        if (Build.VERSION.SDK_INT >= 33 && eff != null) {
            try {
                VibrationAttributes attrs = new VibrationAttributes.Builder()
                        .setUsage(VibrationAttributes.USAGE_ALARM)
                        .build();
                v.vibrate(eff, attrs);
                lastPath = "alarm";
                return "ok:alarm";
            } catch (Exception ignored) {
            }
        }
        /* 二级：安卓 8~12，用 AudioAttributes 把用途标成闹钟 */
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && eff != null) {
            try {
                AudioAttributes aa = new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .build();
                v.vibrate(eff, aa);
                lastPath = "alarm-audio";
                return "ok:alarm-audio";
            } catch (Exception ignored) {
            }
        }
        /* 三级：普通震动（沿用默认触感通道） */
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && eff != null) {
            try {
                v.vibrate(eff);
                lastPath = "plain";
                return "ok:plain";
            } catch (Exception ignored) {
            }
        }
        /* 四级：老接口，给个长一点的时长硬震 */
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                long ms = longTest ? 2200L : (done ? 1400L : 200L);
                v.vibrate(ms);
            } else {
                v.vibrate(pattern, -1);
            }
            lastPath = "duration";
            return "ok:duration";
        } catch (Exception e) {
            lastPath = "fail:" + e.getClass().getSimpleName();
        }
        return lastPath;
    }

    private static VibrationEffect buildEffect(Vibrator v, long[] pattern, boolean strong) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null;
        try {
            boolean amp = false;
            try {
                amp = v.hasAmplitudeControl();
            } catch (Exception ignored) {
            }
            if (amp) {
                int[] amps = new int[pattern.length];
                for (int i = 0; i < amps.length; i++) amps[i] = (i % 2 == 1) ? 255 : 0;
                return VibrationEffect.createWaveform(pattern, amps, -1);
            }
            return VibrationEffect.createWaveform(pattern, -1);
        } catch (Exception e) {
            try {
                return VibrationEffect.createWaveform(pattern, -1);
            } catch (Exception e2) {
                return null;
            }
        }
    }

    /** 统一取马达：安卓 12 以后走 VibratorManager，个别机型默认马达取不到时再退回老接口 */
    static Vibrator pick(Context ctx) {
        Vibrator fallback = null;
        try {
            fallback = (Vibrator) ctx.getSystemService(Context.VIBRATOR_SERVICE);
        } catch (Exception ignored) {
        }
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                VibratorManager vm =
                        (VibratorManager) ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
                if (vm != null) {
                    Vibrator d = vm.getDefaultVibrator();
                    if (d != null && d.hasVibrator()) return d;
                    int[] ids = vm.getVibratorIds();
                    for (int id : ids) {
                        Vibrator one = vm.getVibrator(id);
                        if (one != null && one.hasVibrator()) return one;
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return fallback;
    }

    /** 机型现状，一行写清：马达有没有、能不能调振幅、系统触感反馈开没开 */
    static String probe(Context ctx) {
        if (ctx == null) return "noContext";
        try {
            Vibrator v = pick(ctx);
            if (v == null) return "无马达服务";
            boolean has = v.hasVibrator();
            boolean amp = false;
            try {
                amp = v.hasAmplitudeControl();
            } catch (Exception ignored) {
            }
            String haptic = "未知";
            try {
                int h = Settings.System.getInt(ctx.getContentResolver(), "haptic_feedback_enabled", -1);
                if (h == 0) haptic = "已关";
                else if (h == 1) haptic = "已开";
            } catch (Exception ignored) {
            }
            return (has ? "有马达" : "无马达") + " · 振幅" + (amp ? "可控" : "不可控")
                    + " · 触感反馈" + haptic;
        } catch (Exception e) {
            return "读取失败";
        }
    }
}
