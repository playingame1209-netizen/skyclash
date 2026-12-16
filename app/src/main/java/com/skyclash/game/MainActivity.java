package com.skyclash.game;

import android.app.Activity;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.content.Context;
import android.net.wifi.WifiManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Skyclash: runs the game (assets/index.html) full screen in a WebView. */
public class MainActivity extends Activity {
    private WebView web;
    private LanServer server;

    /** Bridge the game uses for hotspot play: window.SkyNative in JavaScript. */
    public class SkyNative {
        @JavascriptInterface public String startHost() {
            try {
                if (server == null) { server = new LanServer(); server.start(); }
                String ip = ips();
                return ip.isEmpty() ? "this phone" : ip;
            } catch (Exception e) { return ""; }
        }
        @JavascriptInterface public void stopHost() { if (server != null) { server.shutdown(); server = null; } }
        @JavascriptInterface public String gateway() {
            try {
                WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                int g = wm.getDhcpInfo().gateway;
                if (g == 0) return "";
                return (g & 255) + "." + ((g >> 8) & 255) + "." + ((g >> 16) & 255) + "." + ((g >> 24) & 255);
            } catch (Exception e) { return ""; }
        }
        @JavascriptInterface public String ips() {
            List<String> best = new ArrayList<>(), other = new ArrayList<>();
            try {
                for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                    if (!ni.isUp() || ni.isLoopback()) continue;
                    String n = ni.getName().toLowerCase();
                    for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                        if (!(a instanceof Inet4Address) || a.isLoopbackAddress()) continue;
                        String ip = a.getHostAddress();
                        if (n.contains("ap") || n.contains("wlan") || n.contains("swlan")) best.add(ip); else other.add(ip);
                    }
                }
            } catch (Exception ignored) { }
            best.addAll(other);
            return best.isEmpty() ? "" : String.join(" or ", best.subList(0, Math.min(2, best.size())));
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        web.setWebViewClient(new WebViewClient());
        web.setWebChromeClient(new WebChromeClient());
        web.addJavascriptInterface(new SkyNative(), "SkyNative");
        setContentView(web);
        web.loadUrl("file:///android_asset/index.html?app=1");
        hideBars();
    }

    private void hideBars() {
        View d = getWindow().getDecorView();
        d.setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
        if (Build.VERSION.SDK_INT >= 28) {
            getWindow().getAttributes().layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) { super.onWindowFocusChanged(hasFocus); if (hasFocus) hideBars(); }
    @Override protected void onDestroy() { if (server != null) { server.shutdown(); server = null; } super.onDestroy(); }
    @Override protected void onPause() { super.onPause(); if (web != null) web.onPause(); }
    @Override protected void onResume() { super.onResume(); if (web != null) web.onResume(); }
    @Override public void onBackPressed() {
        // Back opens the in-game Leave / Back flow instead of closing the app straight away
        web.evaluateJavascript("(function(){var on=function(id){var e=document.getElementById(id);return !!e&&(' '+e.className+' ').indexOf(' on ')>=0};"
            + "if(on('settings')||on('custom')||on('confirm')){dispatchEvent(new KeyboardEvent('keydown',{key:'Escape'}));return 'handled'}"
            + "var m=document.getElementById('menuBtn');if(m&&!m.hidden){m.click();return 'handled'}"
            + "if(on('net')){document.getElementById('netBack').click();return 'handled'}"
            + "if(on('end')){document.getElementById('backBtn').click();return 'handled'}return 'exit'})()",
            v -> { if (v != null && v.contains("exit")) finish(); });
    }
}
