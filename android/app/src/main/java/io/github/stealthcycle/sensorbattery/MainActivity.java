package io.github.stealthcycle.sensorbattery;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Insets;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.View;
import android.view.WindowInsets;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Shows the app's screens (bundled in assets) and does all Bluetooth work for them natively. */
@SuppressLint("MissingPermission") // problem() is checked before every Bluetooth call.
public class MainActivity extends Activity {
    /** Made-up address the bundled screens are served from. Nothing is ever fetched from the internet. */
    static final String HOST = "appassets.androidplatform.net";
    private static final int REQ_PERM = 1, REQ_ENABLE = 2, REQ_SAVE = 3, REQ_OPEN = 4;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    /** Devices as the scanner delivered them: they carry the address type that connecting needs. */
    private final Map<String, BluetoothDevice> devices = new ConcurrentHashMap<>();
    private final Map<String, Long> lastSent = new HashMap<>();
    private final ArrayDeque<Long> scanStarts = new ArrayDeque<>();

    private FrameLayout root;
    private WebView web;
    private BluetoothAdapter adapter;
    private SharedPreferences prefs;
    private boolean scanning, refusedForGood;
    private long askedAt;
    private static long pageLostAt;
    private volatile BatteryReader reader;
    private ValueCallback<Uri[]> fileCallback;
    private String pendingSave;

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"}) // Only bundled pages are ever loaded.
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        BluetoothManager bm = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        adapter = bm == null ? null : bm.getAdapter();
        prefs = getSharedPreferences("app", MODE_PRIVATE);

        root = new FrameLayout(this);
        web = new WebView(this);
        root.addView(web, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        // Android 15+ draws apps behind the system bars, so keep the page clear of them.
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((v, in) -> {
                Insets i = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                v.setPadding(i.left, i.top, i.right, i.bottom);
                return WindowInsets.CONSUMED;
            });
        } else {
            root.setFitsSystemWindows(true);
        }
        applyTheme(prefs.getBoolean("dark", true));

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setTextZoom(100);
        if (BuildConfig.DEBUG) WebView.setWebContentsDebuggingEnabled(true);
        web.setWebViewClient(new Pages());
        web.setWebChromeClient(new Files());
        web.addJavascriptInterface(new Bridge(), "NativeBle");
        web.loadUrl("https://" + HOST + "/index.html");

        // Bluetooth's broadcast comes from its own system app, so it only arrives with EXPORTED.
        // Other apps can't send it: Android protects it.
        IntentFilter f = new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(btState, f, Context.RECEIVER_EXPORTED);
        else registerReceiver(btState, f);
    }

    private final BroadcastReceiver btState = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            int st = i.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1);
            if (st == BluetoothAdapter.STATE_ON || st == BluetoothAdapter.STATE_OFF) {
                if (st == BluetoothAdapter.STATE_OFF) scanning = false;
                sendState(false);
            }
        }
    };

    @Override protected void onResume() { super.onResume(); web.onResume(); sendState(false); }

    @Override protected void onStop() { super.onStop(); if (scanning) { stopScan(); send("scanEnd", null); } }

    @Override protected void onDestroy() {
        unregisterReceiver(btState);
        stopScan();
        BatteryReader r = reader;
        if (r != null) r.cancel();
        worker.shutdown();
        web.destroy();
        super.onDestroy();
    }

    /** Back closes an open panel first, then leaves the app. */
    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() {
        web.evaluateJavascript("!!(window.__back&&window.__back())", v -> { if (!"true".equals(v)) moveTaskToBack(true); });
    }

    private void applyTheme(boolean dark) {
        int bg = Color.parseColor(dark ? "#0F1424" : "#EEF1F7");
        root.setBackgroundColor(bg);
        web.setBackgroundColor(bg);
        int light = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        View d = getWindow().getDecorView();
        int f = d.getSystemUiVisibility();
        d.setSystemUiVisibility(dark ? f & ~light : f | light);
    }

    // ---------- Messages to the page ----------
    private void send(String type, JSONObject o) {
        try { if (o == null) o = new JSONObject(); o.put("t", type); } catch (JSONException e) { return; }
        // JSON is valid JavaScript once the two line separators are escaped.
        String js = "window.__native&&window.__native(" + o.toString().replace("\u2028", "\\u2028").replace("\u2029", "\\u2029") + ")";
        main.post(() -> { if (!isDestroyed()) web.evaluateJavascript(js, null); });
    }

    private static JSONObject obj(Object... kv) {
        JSONObject o = new JSONObject();
        try { for (int i = 0; i < kv.length; i += 2) o.put((String) kv[i], kv[i + 1] == null ? JSONObject.NULL : kv[i + 1]); }
        catch (JSONException e) { throw new IllegalArgumentException(e); }
        return o;
    }

    private void sendState(boolean fixDone) { send("state", obj("problem", problem(), "done", fixDone)); }

    // ---------- What Bluetooth still needs ----------
    private static String[] permissions() {
        return Build.VERSION.SDK_INT >= 31
                ? new String[]{Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT}
                : new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION};
    }

    private boolean permitted() {
        for (String p : permissions())
            if (!p.equals(Manifest.permission.ACCESS_COARSE_LOCATION) && checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return false;
        return true;
    }

    /** Empty when ready, otherwise the first thing in the way. */
    private String problem() {
        if (adapter == null) return "none";
        if (!permitted()) return refusedForGood ? "denied" : "perm";
        if (!adapter.isEnabled()) return "off";
        if (Build.VERSION.SDK_INT <= 30) {
            LocationManager lm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
            boolean on = Build.VERSION.SDK_INT >= 28 ? lm != null && lm.isLocationEnabled()
                    : lm != null && (lm.isProviderEnabled(LocationManager.GPS_PROVIDER) || lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER));
            if (!on) return "location";
        }
        return "";
    }

    @SuppressWarnings("deprecation")
    private void fix() {
        try {
            switch (problem()) {
                case "perm": askedAt = SystemClock.elapsedRealtime(); requestPermissions(permissions(), REQ_PERM); return;
                case "off": startActivityForResult(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), REQ_ENABLE); return;
                case "denied": startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", getPackageName(), null))); break;
                case "location": startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)); break;
                default:
            }
        } catch (ActivityNotFoundException | SecurityException ignored) { }
        sendState(true);
    }

    @Override public void onRequestPermissionsResult(int req, String[] perms, int[] results) {
        super.onRequestPermissionsResult(req, perms, results);
        if (req != REQ_PERM) return;
        // Android answers at once, without showing its question, when it was refused for good.
        refusedForGood = results.length > 0 && !permitted() && SystemClock.elapsedRealtime() - askedAt < 500
                && !shouldShowRequestPermissionRationale(permissions()[0]);
        sendState(true);
    }

    // ---------- Scanning ----------
    private final ScanCallback onScan = new ScanCallback() {
        @Override public void onScanResult(int type, ScanResult res) {
            BluetoothDevice d = res.getDevice();
            String a = d.getAddress();
            devices.put(a, d);
            long now = SystemClock.elapsedRealtime();
            Long last = lastSent.get(a);
            if (last != null && now - last < 500) return;
            lastSent.put(a, now);
            ScanRecord rec = res.getScanRecord();
            String name = rec == null ? null : rec.getDeviceName();
            JSONArray svcs = new JSONArray(), makers = new JSONArray();
            if (rec != null) {
                if (rec.getServiceUuids() != null) for (ParcelUuid u : rec.getServiceUuids()) svcs.put(u.toString());
                if (rec.getManufacturerSpecificData() != null)
                    for (int i = 0; i < rec.getManufacturerSpecificData().size(); i++) makers.put(rec.getManufacturerSpecificData().keyAt(i));
            }
            send("adv", obj("a", a, "n", clean(name != null ? name : d.getName()), "r", res.getRssi(), "s", svcs, "c", makers));
        }
        @Override public void onScanFailed(int code) {
            scanning = false;
            send("scanErr", obj("code", code));
        }
    };

    private static String clean(String n) { return n == null ? "" : n.replace("\0", "").trim(); }

    private final Runnable startLater = this::startScan;

    private void startScan() {
        main.removeCallbacks(startLater);
        if (scanning) return;
        if (!problem().isEmpty()) { sendState(false); send("scanErr", obj("code", -1)); return; }
        // Android silently ignores an app that starts more than 5 scans in 30 seconds.
        long now = SystemClock.elapsedRealtime();
        while (!scanStarts.isEmpty() && now - scanStarts.peek() > 31000) scanStarts.poll();
        if (scanStarts.size() >= 5) { main.postDelayed(startLater, 31000 - (now - scanStarts.peek()) + 50); send("scanWait", null); return; }
        BluetoothLeScanner sc = adapter.getBluetoothLeScanner();
        if (sc == null) { send("scanErr", obj("code", -1)); return; }
        scanStarts.add(now);
        lastSent.clear();
        scanning = true;
        try {
            sc.startScan(null, new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), onScan);
            send("scanOn", null);
            // A sensor another app on this phone holds open stops advertising, but can still be read.
            BluetoothManager bm = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
            for (BluetoothDevice d : bm.getConnectedDevices(BluetoothProfile.GATT)) {
                devices.put(d.getAddress(), d);
                send("adv", obj("a", d.getAddress(), "n", clean(d.getName()), "r", null, "s", new JSONArray(), "c", new JSONArray()));
            }
        } catch (SecurityException | IllegalStateException e) {
            scanning = false;
            send("scanErr", obj("code", -1));
        }
    }

    private void stopScan() {
        main.removeCallbacks(startLater);
        if (!scanning) return;
        scanning = false;
        try {
            BluetoothLeScanner sc = adapter.getBluetoothLeScanner();
            if (sc != null) sc.stopScan(onScan);
        } catch (SecurityException | IllegalStateException ignored) { }
    }

    // ---------- Reading ----------
    private void read(int id, String address) {
        worker.execute(() -> {
            BatteryReader.Result r;
            try {
                BluetoothDevice d = devices.get(address);
                if (d == null) d = adapter.getRemoteDevice(address);
                BatteryReader br = new BatteryReader(getApplicationContext(), d, m -> send("progress", obj("id", id, "m", m)));
                reader = br;
                r = br.run();
            } catch (RuntimeException e) {
                r = new BatteryReader.Result();
                r.error = e.getClass().getSimpleName() + ": " + e.getMessage();
                r.log.add(r.error);
            } finally { reader = null; }
            send("result", obj("id", id, "level", r.level, "connected", r.connected, "missing", r.missing, "error", r.error,
                    "svcs", new JSONArray(r.services), "info", new JSONObject(r.info), "log", new JSONArray(r.log)));
        });
    }

    // ---------- Files ----------
    @SuppressWarnings("deprecation")
    @Override protected void onActivityResult(int req, int code, Intent data) {
        super.onActivityResult(req, code, data);
        Uri uri = code == RESULT_OK && data != null ? data.getData() : null;
        if (req == REQ_ENABLE) sendState(true);
        else if (req == REQ_OPEN && fileCallback != null) {
            fileCallback.onReceiveValue(uri == null ? null : new Uri[]{uri});
            fileCallback = null;
        } else if (req == REQ_SAVE) {
            String text = pendingSave;
            pendingSave = null;
            if (uri == null) return;
            boolean ok = false;
            if (text != null) try (OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                if (out != null) { out.write(text.getBytes(StandardCharsets.UTF_8)); ok = true; }
            } catch (IOException | SecurityException ignored) { }
            send("saved", obj("ok", ok));
        }
    }

    private final class Files extends WebChromeClient {
        @SuppressWarnings("deprecation")
        @Override public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
            if (fileCallback != null) fileCallback.onReceiveValue(null);
            fileCallback = cb;
            try {
                // Any type: many file apps don't label .json files as JSON.
                startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_OPEN);
                return true;
            } catch (ActivityNotFoundException e) { fileCallback = null; return false; }
        }
    }

    // ---------- Bundled pages ----------
    private final class Pages extends WebViewClient {
        @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest q) {
            String path = q.getUrl().getPath();
            if (HOST.equals(q.getUrl().getHost()) && path != null) {
                String name = path.equals("/") ? "index.html" : path.substring(1);
                String type = name.endsWith(".html") ? "text/html" : name.endsWith(".ttf") ? "font/ttf" : name.endsWith(".js") ? "text/javascript" : "application/octet-stream";
                try { return new WebResourceResponse(type, type.startsWith("text/") ? "utf-8" : null, getAssets().open(name)); }
                catch (IOException ignored) { }
            }
            return new WebResourceResponse("text/plain", "utf-8", 404, "Not found", null, new ByteArrayInputStream(new byte[0]));
        }
        /** Android may stop the page's process to free memory. Start the screen again instead of closing. */
        @Override public boolean onRenderProcessGone(WebView v, RenderProcessGoneDetail d) {
            long now = SystemClock.elapsedRealtime();
            if (pageLostAt > 0 && now - pageLostAt < 60000) return false; // It keeps failing: close.
            pageLostAt = now;
            recreate();
            return true;
        }
        @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest q) {
            if (HOST.equals(q.getUrl().getHost())) return false;
            if ("https".equals(q.getUrl().getScheme())) try { startActivity(new Intent(Intent.ACTION_VIEW, q.getUrl())); } catch (ActivityNotFoundException ignored) { }
            return true;
        }
    }

    /** Called by the page, on a background thread. */
    private final class Bridge {
        @JavascriptInterface public String version() { return BuildConfig.VERSION_NAME; }
        @JavascriptInterface public String device() { return Build.MANUFACTURER + " " + Build.MODEL + ", Android " + Build.VERSION.RELEASE; }
        @JavascriptInterface public void ready() { main.post(() -> sendState(false)); }
        @JavascriptInterface public void fix() { main.post(MainActivity.this::fix); }
        @JavascriptInterface public void startScan() { main.post(MainActivity.this::startScan); }
        @JavascriptInterface public void stopScan() { main.post(MainActivity.this::stopScan); }
        @JavascriptInterface public void read(int id, String address) { MainActivity.this.read(id, address); }
        @JavascriptInterface public void theme(boolean dark) {
            prefs.edit().putBoolean("dark", dark).apply();
            main.post(() -> applyTheme(dark));
        }
        @JavascriptInterface public void copy(String text) {
            main.post(() -> ((ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("Sensor batteries", text)));
        }
        @SuppressWarnings("deprecation")
        @JavascriptInterface public void save(String name, String text) {
            main.post(() -> {
                pendingSave = text;
                try {
                    startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                            .setType("application/json").putExtra(Intent.EXTRA_TITLE, name), REQ_SAVE);
                } catch (ActivityNotFoundException e) { pendingSave = null; send("saved", obj("ok", false)); }
            });
        }
    }
}
