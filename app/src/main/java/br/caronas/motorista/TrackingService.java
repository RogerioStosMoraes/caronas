package br.caronas.motorista;

import android.app.*;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.location.*;
import android.os.*;
import org.json.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

/** Envia o GPS e o tempo estimado das paradas, mesmo com o Waze aberto ou a tela apagada. */
public class TrackingService extends Service implements LocationListener {
  static volatile boolean running;
  static volatile String position = "";
  private final ScheduledExecutorService pool = Executors.newSingleThreadScheduledExecutor();
  private final Set<String> announced = new HashSet<>();
  private volatile Location last;
  private long lastRoute;
  private LocationManager gps;
  private PowerManager.WakeLock lock;

  @Override public IBinder onBind(Intent i) { return null; }

  @Override public int onStartCommand(Intent i, int flags, int startId) {
    if (running) return START_STICKY;
    NotificationManager n = getSystemService(NotificationManager.class);
    n.createNotificationChannel(new NotificationChannel("gps", "Compartilhamento de localização", NotificationManager.IMPORTANCE_LOW));
    n.createNotificationChannel(new NotificationChannel("stop", "Chegada em paradas", NotificationManager.IMPORTANCE_HIGH));
    try {
      Notification note = note("gps", "Viagem em andamento", "Compartilhando sua localização");
      if (Build.VERSION.SDK_INT >= 29) startForeground(1, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
      else startForeground(1, note);
      gps = getSystemService(LocationManager.class);
      gps.requestLocationUpdates(LocationManager.GPS_PROVIDER, 5000, 0, this, Looper.getMainLooper());
    } catch (SecurityException | IllegalArgumentException e) { stopSelf(); return START_NOT_STICKY; }
    running = true;
    lock = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "caronas:gps");
    lock.acquire(12 * 60 * 60 * 1000L);
    pool.scheduleWithFixedDelay(this::send, 3, 10, TimeUnit.SECONDS);
    return START_STICKY;
  }

  private Notification note(String channel, String title, String text) {
    PendingIntent p = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
    return new Notification.Builder(this, channel).setSmallIcon(android.R.drawable.ic_menu_mylocation)
        .setContentTitle(title).setContentText(text).setStyle(new Notification.BigTextStyle().bigText(text))
        .setContentIntent(p).build();
  }

  @Override public void onLocationChanged(Location l) {
    last = l;
    position = l.getLatitude() + "," + l.getLongitude();
  }
  @Override public void onProviderEnabled(String p) { }
  @Override public void onProviderDisabled(String p) { }
  @Override public void onStatusChanged(String p, int s, Bundle b) { }

  private void send() {
    try {
      Location l = last;
      // nao envia posicao antiga como se fosse atual
      if (l == null || SystemClock.elapsedRealtimeNanos() - l.getElapsedRealtimeNanos() > 60_000_000_000L) return;
      String ride = Api.prefs(this).getString("ride", "");
      JSONObject body = new JSONObject().put("lat", l.getLatitude()).put("lng", l.getLongitude())
          .put("location_at", Instant.now().toString());
      Api.Result r = Api.rest(this, "PATCH", "rides?id=eq." + ride + "&active=is.true", body.toString());
      if (!r.ok()) return;
      if (new JSONArray(r.body).length() == 0) { stopSelf(); return; }

      Api.Result s = Api.rest(this, "GET", "stops?ride_id=eq." + ride + "&done_at=is.null&order=seq", null);
      if (!s.ok()) return;
      JSONArray stops = new JSONArray(s.body);
      if (stops.length() == 0) return;
      arrival(ride, l, stops.getJSONObject(0));

      if (SystemClock.elapsedRealtime() - lastRoute < 30000) return;
      lastRoute = SystemClock.elapsedRealtime();
      StringBuilder c = new StringBuilder(l.getLongitude() + "," + l.getLatitude());
      for (int i = 0; i < stops.length(); i++)
        c.append(';').append(stops.getJSONObject(i).getDouble("lng")).append(',').append(stops.getJSONObject(i).getDouble("lat"));
      Api.Result o = Api.route(c.toString());
      if (!o.ok()) return;
      JSONArray legs = new JSONObject(o.body).getJSONArray("routes").getJSONObject(0).getJSONArray("legs");
      double seconds = 0;
      for (int i = 0; i < stops.length(); i++) {
        seconds += legs.getJSONObject(i).getDouble("duration");
        String eta = Instant.now().plusSeconds((long) seconds).toString();
        Api.rest(this, "PATCH", "stops?id=eq." + stops.getJSONObject(i).getString("id"),
            new JSONObject().put("eta", eta).toString());
      }
    } catch (Exception e) {
      android.util.Log.w("Caronas", "Falha ao enviar posicao: " + e.getClass().getSimpleName());
    }
  }

  private void arrival(String ride, Location l, JSONObject stop) throws Exception {
    float[] d = new float[1];
    Location.distanceBetween(l.getLatitude(), l.getLongitude(), stop.getDouble("lat"), stop.getDouble("lng"), d);
    String id = stop.getString("id");
    if (d[0] > 200 || announced.contains(id)) return;
    Api.Result r = Api.rest(this, "GET", "passengers?ride_id=eq." + ride, null);
    if (!r.ok()) return;
    JSONArray p = new JSONArray(r.body);
    List<String> in = new ArrayList<>(), out = new ArrayList<>();
    for (int i = 0; i < p.length(); i++) {
      JSONObject x = p.getJSONObject(i);
      if (x.getString("pickup_stop").equals(id)) in.add(x.getString("name"));
      if (x.getString("dropoff_stop").equals(id)) out.add(x.getString("name"));
    }
    String text = (in.isEmpty() ? "" : "Embarca: " + String.join(", ", in) + "\n")
        + (out.isEmpty() ? "" : "Desembarca: " + String.join(", ", out));
    getSystemService(NotificationManager.class).notify(2, note("stop", "Você chegou à parada", text.trim()));
    announced.add(id);
  }

  @Override public void onDestroy() {
    running = false;
    position = "";
    if (gps != null) gps.removeUpdates(this);
    if (lock != null && lock.isHeld()) lock.release();
    pool.shutdownNow();
    super.onDestroy();
  }
}
