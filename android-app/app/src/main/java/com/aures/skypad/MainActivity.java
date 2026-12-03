package com.aures.skypad;

import android.annotation.SuppressLint;
import android.content.ClipData;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.journeyapps.barcodescanner.ScanContract;
import com.journeyapps.barcodescanner.ScanOptions;

import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * AURES SkyPad for Android.
 * Shows the SkyPad EFB served by the bridge on the pilot's PC (Lancer-EFB.bat, Wi-Fi mode on),
 * at http://<pc-ip>:47800/efb?k=<PIN>. The PC copy is the single source, so the app is always
 * up to date with the PC version.
 */
public class MainActivity extends AppCompatActivity {
    static final String PREFS = "aures", KEY_URL = "url";
    static final String SETUP = "file:///android_asset/setup.html";

    WebView web;
    FrameLayout root;
    View customView;
    WebChromeClient.CustomViewCallback customCb;
    SharedPreferences prefs;
    ValueCallback<Uri[]> fileCb;
    final ExecutorService pool = Executors.newFixedThreadPool(64);
    final Handler ui = new Handler(Looper.getMainLooper());

    final ActivityResultLauncher<Intent> filePick = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(), r -> {
                if (fileCb == null) return;
                Uri[] res = null;
                Intent d = r.getData();
                if (r.getResultCode() == RESULT_OK && d != null) {
                    ClipData clip = d.getClipData();
                    if (clip != null && clip.getItemCount() > 0) {
                        res = new Uri[clip.getItemCount()];
                        for (int i = 0; i < res.length; i++) res[i] = clip.getItemAt(i).getUri();
                    } else if (d.getData() != null) res = new Uri[]{d.getData()};
                }
                fileCb.onReceiveValue(res);
                fileCb = null;
            });

    final ActivityResultLauncher<ScanOptions> qr = registerForActivityResult(new ScanContract(), r -> {
        if (r.getContents() != null) fromQr(r.getContents());
    });

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);

        root = new FrameLayout(this);
        web = new WebView(this);
        web.setBackgroundColor(0xFF0D1430);
        root.addView(web, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);
        immersive();

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setSupportMultipleWindows(true);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setAllowFileAccess(true);
        s.setUserAgentString(s.getUserAgentString() + " AuresSkyPad/" + BuildConfigVersion());

        web.addJavascriptInterface(new Js(), "AuresApp");
        web.setWebViewClient(new Client());
        web.setWebChromeClient(new Chrome());

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (customView != null) { hideCustom(); return; }
                if (web.canGoBack()) { web.goBack(); return; }
                // Inside SkyPad: go back to the home screen first, then leave the app.
                web.evaluateJavascript("(function(){try{return window.efbBack&&window.efbBack()?1:0}catch(e){return 0}})()", v -> {
                    if (!"1".equals(v)) moveTaskToBack(true);
                });
            }
        });

        if (saved != null) web.restoreState(saved);
        else {
            String u = prefs.getString(KEY_URL, null);
            if (u != null) showWait(); else showSetup(null);
        }
    }

    String BuildConfigVersion() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception e) { return "2"; }
    }

    void immersive() {
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        WindowInsetsControllerCompat c = WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        c.hide(WindowInsetsCompat.Type.systemBars());
        c.setSystemBarsBehavior(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) immersive();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        web.saveState(out);
    }

    @Override
    protected void onDestroy() {
        pool.shutdownNow();
        super.onDestroy();
    }

    /** "Waiting for your PC…" screen: retries by itself until the PC answers (see autoConnect). */
    void showWait() { web.loadUrl(SETUP + "?wait=1"); }

    void showSetup(String err) {
        web.loadUrl(SETUP + (err != null ? "?err=" + err : ""));
    }

    boolean isPc(Uri u) {
        String saved = prefs.getString(KEY_URL, null);
        if (saved == null || u.getHost() == null) return false;
        Uri s = Uri.parse(saved);
        return u.getHost().equals(s.getHost()) && u.getPort() == s.getPort();
    }

    void openExternal(Uri u) {
        try { startActivity(new Intent(Intent.ACTION_VIEW, u)); }
        catch (Exception e) { Toast.makeText(this, "No app can open this link", Toast.LENGTH_SHORT).show(); }
    }

    void js(String code) { ui.post(() -> web.evaluateJavascript(code, null)); }

    static String q(String s) { return "'" + s.replace("\\", "\\\\").replace("'", "\\'") + "'"; }

    // ---------- connecting to the PC ----------
    void fromQr(String text) {
        try {
            Uri u = Uri.parse(text.trim());
            String k = u.getQueryParameter("k");
            if ("http".equals(u.getScheme()) && u.getPort() == 47800 && "/efb".equals(u.getPath()) && k != null && k.matches("\\d{6}")) {
                tryConnect(u.getHost(), k);
                return;
            }
        } catch (Exception ignored) { }
        Toast.makeText(this, "This is not an AURES SkyPad QR code", Toast.LENGTH_LONG).show();
    }

    void tryConnect(String host, String pin) {
        if (host == null || !host.matches("[A-Za-z0-9.-]{1,253}")) { js("onConnect('ip')"); return; }
        if (pin == null || !pin.matches("\\d{6}")) { js("onConnect('pin')"); return; }
        js("onConnect('wait')");
        pool.execute(() -> {
            int code = probe("http://" + host + ":47800/ping?k=" + pin, 3000);
            if (code == 200) {
                String url = "http://" + host + ":47800/efb?k=" + pin + "&app=android";
                prefs.edit().putString(KEY_URL, url).apply();
                ui.post(() -> web.loadUrl(url));
            } else js(code == 403 ? "onConnect('pin')" : "onConnect('net')");
        });
    }

    static int probe(String url, int timeout) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(timeout);
            c.setReadTimeout(timeout);
            c.setUseCaches(false);
            return c.getResponseCode();
        } catch (Exception e) {
            return -1;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    static String localIp() {
        try {
            Enumeration<NetworkInterface> it = NetworkInterface.getNetworkInterfaces();
            String fallback = "";
            for (NetworkInterface ni : Collections.list(it)) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address && a.isSiteLocalAddress()) {
                        String ip = a.getHostAddress();
                        if (ni.getName().startsWith("wlan") || ni.getName().startsWith("eth")) return ip;
                        if (fallback.isEmpty()) fallback = ip;
                    }
                }
            }
            return fallback;
        } catch (Exception e) {
            return "";
        }
    }

    /** Look for a SkyPad bridge on the local /24 network (port 47800). */
    void findPc() {
        String me = localIp();
        if (me.isEmpty()) { js("onFind([], '')"); return; }
        String prefix = me.substring(0, me.lastIndexOf('.') + 1);
        List<String> found = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch done = new CountDownLatch(254);
        for (int i = 1; i <= 254; i++) {
            final String ip = prefix + i;
            pool.execute(() -> {
                try {
                    int code = probe("http://" + ip + ":47800/ping", 700);
                    if (code == 200 || code == 403) found.add(ip); // 403 = SkyPad bridge asking for the PIN
                } finally {
                    done.countDown();
                }
            });
        }
        new Thread(() -> {
            try { done.await(20, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
            StringBuilder sb = new StringBuilder("[");
            synchronized (found) {
                for (int i = 0; i < found.size(); i++) sb.append(i > 0 ? "," : "").append(q(found.get(i)));
            }
            js("onFind(" + sb.append("]") + ", " + q(me) + ")");
        }).start();
    }


    /**
     * Reconnect without scanning: try the saved PC; if it moved to another address on the Wi-Fi,
     * find the SkyPad bridge on the local network and use the saved PIN. Answers JS onAuto(state):
     * 'ok' (page loading), 'pin' (PIN changed: scan again), 'none' (PC not found yet: retry later).
     */
    volatile boolean autoBusy = false;
    void autoConnect() {
        if (autoBusy) return;
        String saved = prefs.getString(KEY_URL, null);
        if (saved == null) { js("onAuto('pin')"); return; }
        autoBusy = true;
        Uri su = Uri.parse(saved);
        String pin = su.getQueryParameter("k"), host = su.getHost();
        pool.execute(() -> {
            try {
                int code = probe("http://" + host + ":47800/ping?k=" + pin, 2500);
                if (code == 200) { ui.post(() -> web.loadUrl(saved)); js("onAuto('ok')"); return; }
                if (code == 403) { js("onAuto('pin')"); return; }
                String me = localIp();
                if (me.isEmpty()) { js("onAuto('none')"); return; }
                String prefix = me.substring(0, me.lastIndexOf('.') + 1);
                List<String> found = Collections.synchronizedList(new ArrayList<>());
                CountDownLatch done = new CountDownLatch(254);
                for (int i = 1; i <= 254; i++) {
                    final String ip = prefix + i;
                    pool.execute(() -> {
                        try { if (probe("http://" + ip + ":47800/ping?k=" + pin, 700) == 200) found.add(ip); }
                        finally { done.countDown(); }
                    });
                }
                try { done.await(15, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
                if (!found.isEmpty()) {
                    String url = "http://" + found.get(0) + ":47800/efb?k=" + pin + "&app=android";
                    prefs.edit().putString(KEY_URL, url).apply();
                    ui.post(() -> web.loadUrl(url));
                    js("onAuto('ok')");
                } else js("onAuto('none')");
            } finally {
                autoBusy = false;
            }
        });
    }

    // ---------- JavaScript interface (setup page and SkyPad settings) ----------
    class Js {
        @JavascriptInterface public void scan() {
            ui.post(() -> {
                ScanOptions o = new ScanOptions();
                o.setDesiredBarcodeFormats(ScanOptions.QR_CODE);
                o.setPrompt("SkyPad on your PC: Settings > Android / tablet");
                o.setBeepEnabled(false);
                o.setOrientationLocked(false);
                qr.launch(o);
            });
        }
        @JavascriptInterface public void find() { findPc(); }
        @JavascriptInterface public void auto() { autoConnect(); }
        @JavascriptInterface public void forget() { prefs.edit().remove(KEY_URL).apply(); ui.post(() -> showSetup(null)); }
        @JavascriptInterface public void connect(String host, String pin) { tryConnect(host == null ? null : host.trim(), pin == null ? null : pin.trim()); }
        @JavascriptInterface public void setup() { ui.post(() -> showSetup(null)); }
        @JavascriptInterface public void reconnect() {
            String u = prefs.getString(KEY_URL, null);
            if (u != null) ui.post(() -> web.loadUrl(u));
        }
        @JavascriptInterface public String savedHost() {
            String u = prefs.getString(KEY_URL, null);
            return u == null ? "" : Uri.parse(u).getHost();
        }
        @JavascriptInterface public String localIp() { return MainActivity.localIp(); }
        @JavascriptInterface public String version() { return BuildConfigVersion(); }
    }

    // ---------- WebView ----------
    class Client extends WebViewClient {
        @Override
        public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
            Uri u = req.getUrl();
            String sc = u.getScheme();
            if ("file".equals(sc)) return false;
            if (!req.isForMainFrame()) return false;
            if (("http".equals(sc) || "https".equals(sc)) && isPc(u)) return false;
            openExternal(u); // ChartFox, Navigraph, radars, spotify:, etc.
            return true;
        }

        @Override
        public void onReceivedError(WebView v, WebResourceRequest req, WebResourceError e) {
            if (req.isForMainFrame() && !"file".equals(req.getUrl().getScheme())) {
                if (prefs.getString(KEY_URL, null) != null) showWait(); else showSetup("net");
            }
        }

        @Override
        public void onReceivedHttpError(WebView v, WebResourceRequest req, WebResourceResponse r) {
            if (req.isForMainFrame() && r.getStatusCode() == 403) showSetup("pin");
        }
    }

    class Chrome extends WebChromeClient {
        @Override
        public boolean onShowFileChooser(WebView w, ValueCallback<Uri[]> cb, FileChooserParams p) {
            if (fileCb != null) fileCb.onReceiveValue(null);
            fileCb = cb;
            Intent i = new Intent(Intent.ACTION_GET_CONTENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/pdf", "image/*"});
            i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, p.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE);
            try { filePick.launch(i); } catch (Exception e) { fileCb = null; return false; }
            return true;
        }

        @Override
        public boolean onCreateWindow(WebView view, boolean dialog, boolean user, Message msg) {
            // window.open(...) / target=_blank: open the link in the phone's browser or app.
            WebView tmp = new WebView(MainActivity.this);
            tmp.setWebViewClient(new WebViewClient() {
                @Override
                public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                    openExternal(r.getUrl());
                    v.destroy();
                    return true;
                }
            });
            WebView.WebViewTransport t = (WebView.WebViewTransport) msg.obj;
            t.setWebView(tmp);
            msg.sendToTarget();
            return true;
        }

        @Override
        public void onShowCustomView(View view, CustomViewCallback cb) {
            if (customView != null) { cb.onCustomViewHidden(); return; }
            customView = view;
            customCb = cb;
            root.addView(view, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            web.setVisibility(View.GONE);
        }

        @Override
        public void onHideCustomView() { hideCustom(); }
    }

    void hideCustom() {
        if (customView == null) return;
        root.removeView(customView);
        customView = null;
        web.setVisibility(View.VISIBLE);
        if (customCb != null) customCb.onCustomViewHidden();
        customCb = null;
    }
}
