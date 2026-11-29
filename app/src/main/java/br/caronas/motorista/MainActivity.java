package br.caronas.motorista;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.webkit.*;
import android.widget.Toast;
import org.json.JSONObject;
import java.util.concurrent.*;

public class MainActivity extends Activity {
  private static final String BASE = "https://rogeriostosmoraes.github.io/caronas/app/";
  private final ExecutorService pool = Executors.newSingleThreadExecutor();
  private WebView web;

  @Override protected void onCreate(Bundle state) {
    super.onCreate(state);
    web = new WebView(this);
    web.setFitsSystemWindows(true);
    web.getSettings().setJavaScriptEnabled(true);
    web.getSettings().setDomStorageEnabled(true);
    web.setWebChromeClient(new WebChromeClient());
    web.setWebViewClient(new WebViewClient() {
      // links abrem fora do app, para a ponte nativa nunca ficar exposta a outras paginas
      @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
        open(r.getUrl().toString());
        return true;
      }
    });
    web.addJavascriptInterface(new Bridge(), "Android");
    setContentView(web);
    try {
      String html = asset("motorista.html")
          .replace("/*LEAFLET_CSS*/", asset("leaflet.css"))
          .replace("/*LEAFLET_JS*/", asset("leaflet.js"));
      web.loadDataWithBaseURL(BASE, html, "text/html", "UTF-8", null);
    } catch (Exception e) { throw new RuntimeException(e); }
  }

  @Override protected void onDestroy() { pool.shutdown(); web.destroy(); super.onDestroy(); }

  private String asset(String name) throws Exception { return Api.read(getAssets().open(name)); }

  private void open(String url) {
    try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); }
    catch (Exception e) { Toast.makeText(this, "Não foi possível abrir o link", Toast.LENGTH_LONG).show(); }
  }

  private interface Call { Api.Result run() throws Exception; }

  private void async(String id, Call call) {
    pool.execute(() -> {
      Api.Result r;
      try { r = call.run(); } catch (Exception e) { r = new Api.Result(0, ""); }
      String js = "done(" + JSONObject.quote(id) + "," + r.status + "," + JSONObject.quote(r.body) + ")";
      runOnUiThread(() -> { if (!isDestroyed()) web.evaluateJavascript(js, null); });
    });
  }

  private boolean hasLocation() {
    return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
  }

  @Override public void onRequestPermissionsResult(int code, String[] p, int[] r) {
    if (code == 1) { if (hasLocation()) startTracking(); else
      Toast.makeText(this, "Permita a localização precisa para compartilhar o GPS", Toast.LENGTH_LONG).show(); }
  }

  private void startTracking() { startForegroundService(new Intent(this, TrackingService.class)); }

  private final class Bridge {
    @JavascriptInterface public void login(String id, String email, String pass) { async(id, () -> Api.login(MainActivity.this, email, pass)); }
    @JavascriptInterface public void rest(String id, String m, String path, String body) { async(id, () -> Api.rest(MainActivity.this, m, path, body)); }
    @JavascriptInterface public void geocode(String id, String q) { async(id, () -> { Thread.sleep(1100); return Api.geocode(q); }); }
    @JavascriptInterface public void route(String id, String c) { async(id, () -> Api.route(c)); }
    @JavascriptInterface public boolean logged() { return Api.prefs(MainActivity.this).contains("refresh"); }
    @JavascriptInterface public void logout() { stop(); Api.prefs(MainActivity.this).edit().clear().apply(); }
    @JavascriptInterface public boolean tracking() { return TrackingService.running; }
    @JavascriptInterface public String position() { return TrackingService.position; }
    @JavascriptInterface public void open(String url) { runOnUiThread(() -> MainActivity.this.open(url)); }
    @JavascriptInterface public void start(String rideId) {
      Api.prefs(MainActivity.this).edit().putString("ride", rideId).apply();
      runOnUiThread(() -> {
        if (hasLocation()) { startTracking(); return; }
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.POST_NOTIFICATIONS}, 1);
        else requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION}, 1);
      });
    }
    @JavascriptInterface public void stop() { stopService(new Intent(MainActivity.this, TrackingService.class)); }
  }
}
