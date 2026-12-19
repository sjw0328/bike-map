package io.github.sjw0328.bikemap;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.media.AudioAttributes;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.MediaStore;
import android.provider.Settings;
import android.speech.tts.TextToSpeech;
import android.view.View;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import androidx.webkit.WebViewAssetLoader;

import org.json.JSONArray;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public class MainActivity extends Activity {
    private static final String HOST = "appassets.androidplatform.net";
    private static final String START = "https://" + HOST + "/assets/index.html";
    private static final int REQ_LOC = 1, REQ_FILE = 2, REQ_NOTI = 3;

    private WebView web;
    private WebViewAssetLoader assets;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextToSpeech tts;
    private boolean ttsReady;
    private ValueCallback<Uri[]> fileCb;

    // 위치
    private LocationManager lm;
    private final Set<Integer> watchIds = new HashSet<>(), onceIds = new HashSet<>();
    private final List<Runnable> afterPerm = new ArrayList<>();
    private boolean listening, askingLoc;
    private long lastGpsAt;

    private final LocationListener listener = new LocationListener() {
        @Override public void onLocationChanged(Location l) { onLoc(l); }
        @Override public void onProviderEnabled(String p) {}
        @Override public void onProviderDisabled(String p) {}
        @Override public void onStatusChanged(String p, int s, Bundle b) {}
    };

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        lm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
        tts = new TextToSpeech(this, st -> {
            if (st == TextToSpeech.SUCCESS) {
                tts.setLanguage(Locale.KOREAN);
                tts.setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
                ttsReady = true;
            }
        });

        assets = new WebViewAssetLoader.Builder()
                .setDomain(HOST)
                .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
                .build();

        web = new WebView(this);
        web.setBackgroundColor(Color.BLACK);
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setUserAgentString(s.getUserAgentString() + " BikeMapApp/1.0");
        // 화면이 안 보여도 페이지(주행 계산)가 멈추지 않게
        web.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false);

        web.addJavascriptInterface(new Bridge(), "Native");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                return assets.shouldInterceptRequest(r.getUrl());
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if (HOST.equals(u.getHost())) return false;
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, u));
                } catch (ActivityNotFoundException ignored) {}
                return true;
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (fileCb != null) fileCb.onReceiveValue(null);
                fileCb = cb;
                Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                try {
                    startActivityForResult(Intent.createChooser(i, "GPX 파일 선택"), REQ_FILE);
                } catch (ActivityNotFoundException e) {
                    fileCb = null;
                    return false;
                }
                return true;
            }
        });

        if (saved != null) web.restoreState(saved);
        else web.loadUrl(START);
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        web.saveState(out);
    }

    @Override
    public void onBackPressed() {
        if (web.canGoBack()) web.goBack();
        else moveTaskToBack(true); // 앱을 끄지 않고 뒤로 보냄 (주행 기록 유지)
    }

    @Override
    protected void onDestroy() {
        stopListening();
        stopService(new Intent(this, RideService.class));
        if (tts != null) tts.shutdown();
        web.destroy();
        super.onDestroy();
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        if (req == REQ_FILE && fileCb != null) {
            fileCb.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(res, data));
            fileCb = null;
            return;
        }
        super.onActivityResult(req, res, data);
    }

    /* ---------------- 위치 ---------------- */

    private boolean hasLoc() {
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private void withLoc(Runnable r) {
        if (hasLoc()) { r.run(); return; }
        afterPerm.add(r);
        if (askingLoc) return;
        askingLoc = true;
        requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION}, REQ_LOC);
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        if (req != REQ_LOC) return;
        askingLoc = false;
        List<Runnable> todo = new ArrayList<>(afterPerm);
        afterPerm.clear();
        if (hasLoc()) {
            for (Runnable r : todo) r.run();
        } else {
            watchIds.clear();
            onceIds.clear();
            js("window.__geo&&__geo.denied()");
            if (!shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION)) {
                Toast.makeText(this, "위치 권한이 꺼져 있어요. 권한 → 위치 → 허용으로 바꿔 주세요", Toast.LENGTH_LONG).show();
                try {
                    startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", getPackageName(), null)));
                } catch (ActivityNotFoundException ignored) {}
            }
        }
    }

    private void geoStart(int id, boolean watch, long maxAge) {
        withLoc(() -> {
            if (!watch && maxAge > 0) {
                Location best = lastKnown();
                if (best != null && ageMs(best) <= maxAge) {
                    js("window.__geo&&__geo.fix(" + toJson(best) + "," + id + ")");
                    return;
                }
            }
            if (watch) watchIds.add(id); else onceIds.add(id);
            if (!lm.isProviderEnabled(LocationManager.GPS_PROVIDER))
                Toast.makeText(this, "폰의 위치(GPS)를 켜 주세요", Toast.LENGTH_LONG).show();
            startListening();
            updateService();
        });
    }

    private void geoStop(int id) {
        watchIds.remove(id);
        onceIds.remove(id);
        if (watchIds.isEmpty() && onceIds.isEmpty()) stopListening();
        updateService();
    }

    @SuppressWarnings("MissingPermission")
    private void startListening() {
        if (listening || !hasLoc()) return;
        listening = true;
        lastGpsAt = 0;
        try {
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER))
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0, listener, Looper.getMainLooper());
        } catch (Exception ignored) {}
        try {
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER))
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 2000, 0, listener, Looper.getMainLooper());
        } catch (Exception ignored) {}
    }

    private void stopListening() {
        if (!listening) return;
        listening = false;
        try { lm.removeUpdates(listener); } catch (Exception ignored) {}
    }

    private void onLoc(Location l) {
        boolean gps = LocationManager.GPS_PROVIDER.equals(l.getProvider());
        if (gps) lastGpsAt = SystemClock.elapsedRealtime();
        // GPS가 잡히는 동안엔 부정확한 기지국 위치는 버림
        else if (lastGpsAt > 0 && SystemClock.elapsedRealtime() - lastGpsAt < 10000) return;
        onceIds.clear();
        if (watchIds.isEmpty()) stopListening();
        js("window.__geo&&__geo.fix(" + toJson(l) + ")");
    }

    @SuppressWarnings("MissingPermission")
    private Location lastKnown() {
        Location best = null;
        for (String p : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER}) {
            try {
                Location l = lm.getLastKnownLocation(p);
                if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
            } catch (Exception ignored) {}
        }
        return best;
    }

    private static long ageMs(Location l) {
        return (SystemClock.elapsedRealtimeNanos() - l.getElapsedRealtimeNanos()) / 1_000_000L;
    }

    private static String num(boolean has, double v) {
        return has && !Double.isNaN(v) ? String.valueOf(v) : "null";
    }

    private static String toJson(Location l) {
        boolean va = Build.VERSION.SDK_INT >= 26 && l.hasVerticalAccuracy();
        return "{\"lat\":" + l.getLatitude() + ",\"lng\":" + l.getLongitude()
                + ",\"alt\":" + num(l.hasAltitude(), l.getAltitude())
                + ",\"acc\":" + num(l.hasAccuracy(), l.getAccuracy())
                + ",\"altAcc\":" + (va ? String.valueOf(l.getVerticalAccuracyMeters()) : "null")
                + ",\"head\":" + num(l.hasBearing(), l.getBearing())
                + ",\"spd\":" + num(l.hasSpeed(), l.getSpeed())
                + ",\"t\":" + (System.currentTimeMillis() - ageMs(l)) + "}";
    }

    /* 주행 중(위치 계속 받는 중)이면 알림을 띄운 백그라운드 서비스로 앱이 꺼지지 않게 함 */
    private void updateService() {
        Intent i = new Intent(this, RideService.class);
        if (!watchIds.isEmpty()) {
            if (Build.VERSION.SDK_INT >= 33
                    && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTI);
            try { startForegroundService(i); } catch (Exception ignored) {}
        } else {
            stopService(i);
        }
    }

    private void js(String code) {
        ui.post(() -> web.evaluateJavascript(code, null));
    }

    /* ---------------- 기타 ---------------- */

    private void saveFile(String name, String mime, String text) {
        byte[] data = text.getBytes(StandardCharsets.UTF_8);
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Downloads.DISPLAY_NAME, name);
                cv.put(MediaStore.Downloads.MIME_TYPE, mime);
                cv.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                Uri u = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                if (u == null) throw new Exception("insert failed");
                try (OutputStream o = getContentResolver().openOutputStream(u)) { o.write(data); }
                Toast.makeText(this, "다운로드 폴더에 저장했어요: " + name, Toast.LENGTH_LONG).show();
            } else {
                File dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                File f = new File(dir, name);
                try (FileOutputStream o = new FileOutputStream(f)) { o.write(data); }
                Toast.makeText(this, "저장했어요: " + f.getAbsolutePath(), Toast.LENGTH_LONG).show();
            }
        } catch (Exception e) {
            Toast.makeText(this, "저장하지 못했어요", Toast.LENGTH_LONG).show();
        }
    }

    private void vibrate(String json) {
        Vibrator v = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
        if (v == null || !v.hasVibrator()) return;
        try {
            long[] pat;
            json = json.trim();
            if (json.startsWith("[")) {
                JSONArray a = new JSONArray(json);
                pat = new long[a.length() + 1];
                for (int k = 0; k < a.length(); k++) pat[k + 1] = Math.max(0, a.optLong(k));
            } else {
                pat = new long[]{0, Math.max(0, (long) Double.parseDouble(json))};
            }
            long sum = 0;
            for (long t : pat) sum += t;
            if (sum == 0) { v.cancel(); return; }
            v.vibrate(VibrationEffect.createWaveform(pat, -1));
        } catch (Exception ignored) {}
    }

    private void setBar(String c) {
        int color;
        try { color = Color.parseColor(c.trim()); } catch (Exception e) { return; }
        getWindow().setStatusBarColor(color);
        getWindow().setNavigationBarColor(color);
        boolean light = (Color.red(color) * 299 + Color.green(color) * 587 + Color.blue(color) * 114) / 1000 > 150;
        View d = getWindow().getDecorView();
        int f = d.getSystemUiVisibility();
        int mask = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        d.setSystemUiVisibility(light ? (f | mask) : (f & ~mask));
    }

    private class Bridge {
        @JavascriptInterface public void geoStart(int id, boolean watch, double maxAge) {
            ui.post(() -> MainActivity.this.geoStart(id, watch, (long) maxAge));
        }
        @JavascriptInterface public void geoStop(int id) { ui.post(() -> MainActivity.this.geoStop(id)); }
        @JavascriptInterface public String geoPerm() { return hasLoc() ? "granted" : "prompt"; }
        @JavascriptInterface public void speak(String text, double rate) {
            if (!ttsReady) return;
            tts.setSpeechRate((float) rate);
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "bike");
        }
        @JavascriptInterface public void stopSpeak() { if (ttsReady) tts.stop(); }
        @JavascriptInterface public void keepScreen(boolean on) {
            ui.post(() -> {
                if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            });
        }
        @JavascriptInterface public void vibrate(String json) { MainActivity.this.vibrate(json); }
        @JavascriptInterface public void save(String name, String mime, String text) {
            ui.post(() -> saveFile(name, mime, text));
        }
        @JavascriptInterface public void setBar(String c) { ui.post(() -> MainActivity.this.setBar(c)); }
    }
}
