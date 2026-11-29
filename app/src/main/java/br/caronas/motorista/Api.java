package br.caronas.motorista;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONObject;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;

/** Acesso ao Supabase, mapas e rotas. Unico dono da sessao (usado pela tela e pelo servico). */
final class Api {
  static final String URL_BASE = "https://keqfclsniqmakdxkgehg.supabase.co";
  static final String KEY = "sb_publishable_o0V-vEwPNCxw0eMa_c-Nug_bjznUO49";

  static final class Result {
    final int status; final String body;
    Result(int s, String b) { status = s; body = b; }
    boolean ok() { return status >= 200 && status < 300; }
  }

  static SharedPreferences prefs(Context c) { return c.getSharedPreferences("caronas", Context.MODE_PRIVATE); }

  static Result login(Context c, String email, String password) throws Exception {
    JSONObject b = new JSONObject().put("email", email).put("password", password);
    return token(c, "password", b);
  }

  private static synchronized Result token(Context c, String grant, JSONObject body) throws Exception {
    Result r = http("POST", URL_BASE + "/auth/v1/token?grant_type=" + grant, body.toString(), null);
    if (r.ok()) {
      JSONObject j = new JSONObject(r.body);
      prefs(c).edit().putString("access", j.getString("access_token"))
          .putString("refresh", j.getString("refresh_token")).apply();
    }
    return r;
  }

  private static synchronized boolean refresh(Context c, String used) throws Exception {
    // outra chamada ja renovou
    if (!prefs(c).getString("access", "").equals(used)) return true;
    return token(c, "refresh_token", new JSONObject().put("refresh_token", prefs(c).getString("refresh", ""))).ok();
  }

  static Result rest(Context c, String method, String path, String body) throws Exception {
    String access = prefs(c).getString("access", "");
    if (access.isEmpty()) return new Result(401, "{}");
    Result r = http(method, URL_BASE + "/rest/v1/" + path, body, access);
    if (r.status == 401 && refresh(c, access))
      r = http(method, URL_BASE + "/rest/v1/" + path, body, prefs(c).getString("access", ""));
    return r;
  }

  static Result geocode(String address) throws Exception {
    return http("GET", "https://nominatim.openstreetmap.org/search?format=jsonv2&limit=1&countrycodes=br&q="
        + URLEncoder.encode(address, "UTF-8"), null, null);
  }

  /** coords no formato lng,lat;lng,lat */
  static Result route(String coords) throws Exception {
    return http("GET", "https://router.project-osrm.org/route/v1/driving/" + coords
        + "?overview=full&geometries=geojson", null, null);
  }

  private static Result http(String method, String url, String body, String access) throws Exception {
    HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
    try {
      h.setRequestMethod(method);
      h.setConnectTimeout(15000);
      h.setReadTimeout(20000);
      h.setRequestProperty("User-Agent", "CaronasApp/1.0 (github.com/RogerioStosMoraes/caronas)");
      if (url.startsWith(URL_BASE)) {
        h.setRequestProperty("apikey", KEY);
        if (access != null) h.setRequestProperty("Authorization", "Bearer " + access);
        h.setRequestProperty("Prefer", "return=representation");
      }
      if (body != null && !body.isEmpty()) {
        h.setDoOutput(true);
        h.setRequestProperty("Content-Type", "application/json");
        try (OutputStream o = h.getOutputStream()) { o.write(body.getBytes(StandardCharsets.UTF_8)); }
      }
      int s = h.getResponseCode();
      InputStream in = s < 400 ? h.getInputStream() : h.getErrorStream();
      return new Result(s, in == null ? "" : read(in));
    } finally { h.disconnect(); }
  }

  static String read(InputStream in) throws IOException {
    try (InputStream i = in; ByteArrayOutputStream o = new ByteArrayOutputStream()) {
      byte[] b = new byte[8192];
      for (int n; (n = i.read(b)) > 0; ) o.write(b, 0, n);
      return o.toString("UTF-8");
    }
  }
}
