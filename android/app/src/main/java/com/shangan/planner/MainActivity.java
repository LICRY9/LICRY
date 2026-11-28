package com.shangan.planner;

import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.webkit.WebView;

import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {

    private static final int REQ_NOTIFY = 9001;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        registerPlugin(StudyTimerPlugin.class);   // 留作备用通道
        super.onCreate(savedInstanceState);

        /*
         * 关键：把原生方法直接挂到页面里。
         * Capacitor 的插件桥依赖 capacitor.plugins.json，而手写插件不会被 cap sync 收录，
         * 结果就是 window.Capacitor 在、插件却调不动。这里绕开那套机制。
         */
        try {
            WebView wv = getBridge().getWebView();
            wv.addJavascriptInterface(new NativeBridge(this), "AndroidNative");
        } catch (Exception ignored) {
        }
    }

    /** 安卓 13+ 的通知权限必须由 Activity 申请，供 NativeBridge 回调 */
    void askNotificationPermission() {
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                if (checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                        != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIFY);
                }
            }
        } catch (Exception ignored) {
        }
    }
}
