package de.foxtank.app;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

// Prueft im Hintergrund die Preise (Tankerkoenig) und meldet, wenn der Wunschpreis erreicht ist.
public class AlarmWorker extends Worker {

    private static final String BASE = "https://creativecommons.tankerkoenig.de/json/";

    public AlarmWorker(@NonNull Context c, @NonNull WorkerParameters p) {
        super(c, p);
    }

    private static String euro(double p) {
        return String.format(Locale.GERMANY, "%.3f €", p);
    }

    private static String fuelName(String f) {
        if ("e5".equals(f)) {
            return "Super E5";
        }
        if ("e10".equals(f)) {
            return "Super E10";
        }
        return "Diesel";
    }

    private static class Hit {
        String id;
        String name;
        double price;   // dein Preis (Saeulenpreis minus Rabatt)
        double raw;     // Saeulenpreis
        double disc;
        double dist;
        double lat;
        double lng;
    }

    // Rabatt pro Marke, z. B. [["aral", 0.02]]
    static double brandDisc(JSONArray list, String text) {
        if (list == null) {
            return 0;
        }
        String t = text.toLowerCase(Locale.ROOT);
        double best = 0;
        for (int i = 0; i < list.length(); i++) {
            JSONArray e = list.optJSONArray(i);
            if (e == null) {
                continue;
            }
            String b = e.optString(0, "").toLowerCase(Locale.ROOT).trim();
            double v = e.optDouble(1, 0);
            if (!b.isEmpty() && t.contains(b) && v > best) {
                best = v;
            }
        }
        return best;
    }

    // Widget: guenstigster offener Favorit (mit deinem Rabatt)
    static void updateWidget(Context c, JSONObject pr, String fuel, JSONObject names, JSONObject disc) {
        try {
            String bestId = null;
            double best = 99;
            Iterator<String> it = pr.keys();
            while (it.hasNext()) {
                String id = it.next();
                JSONObject s = pr.optJSONObject(id);
                if (s == null || !"open".equals(s.optString("status")) || !(s.opt(fuel) instanceof Number)) {
                    continue;
                }
                double p = s.optDouble(fuel) - (disc != null ? disc.optDouble(id, 0) : 0);
                if (p > 0 && p < best) {
                    best = p;
                    bestId = id;
                }
            }
            if (bestId == null) {
                return;
            }
            c.getSharedPreferences(TankPlugin.PREFS, Context.MODE_PRIVATE).edit()
                .putString("w_title", fuelName(fuel) + " · Favoriten")
                .putString("w_price", String.format(Locale.GERMANY, "%.3f €", best))
                .putString("w_sub", names != null ? names.optString(bestId, "") : "")
                .putLong("w_time", System.currentTimeMillis())
                .apply();
            FoxWidget.pushAll(c);
        } catch (Exception e) {
            // ignorieren
        }
    }

    @NonNull
    @Override
    public Result doWork() {
        Context c = getApplicationContext();
        SharedPreferences sp = c.getSharedPreferences(TankPlugin.PREFS, Context.MODE_PRIVATE);
        if (!sp.getBoolean("on", false)) {
            return Result.success();
        }
        try {
            JSONObject cfg = new JSONObject(sp.getString("config", "{}"));
            if (cfg.optBoolean("quiet", true)) {
                int h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
                if (h >= 22 || h < 6) {
                    return Result.success();
                }
            }
            String key = cfg.optString("key", "");
            String fuel = cfg.optString("fuel", "e10");
            double limit = cfg.optDouble("limit", 0);
            if (key.isEmpty() || limit <= 0) {
                return Result.success();
            }
            JSONObject names = cfg.optJSONObject("names");
            JSONObject coords = cfg.optJSONObject("coords");
            JSONObject disc = cfg.optJSONObject("disc");
            JSONArray discBrands = cfg.optJSONArray("discBrands");
            JSONArray ids = cfg.optJSONArray("ids");
            boolean doFav = ids != null && ids.length() > 0;
            boolean doArea = cfg.optBoolean("area", false) && cfg.has("lat") && cfg.has("lng");
            // Tankerkoenig erlaubt 1 Abfrage pro Minute: pro Durchgang nur eine Quelle, abwechselnd
            if (doFav && doArea) {
                int turn = sp.getInt("turn", 0);
                sp.edit().putInt("turn", turn + 1).apply();
                if (turn % 2 == 0) {
                    doArea = false;
                } else {
                    doFav = false;
                }
            }
            List<Hit> hits = new ArrayList<>();
            int checked = 0;

            if (doFav) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < ids.length() && i < 10; i++) {
                    if (i > 0) {
                        sb.append(',');
                    }
                    sb.append(ids.getString(i));
                }
                JSONObject r = new JSONObject(TankPlugin.tkGet(c, BASE + "prices.php?ids=" + sb + "&apikey=" + URLEncoder.encode(key, "UTF-8")));
                if (!r.optBoolean("ok", false)) {
                    throw new Exception(r.optString("message", "Fehler bei Tankerkoenig"));
                }
                JSONObject pr = r.optJSONObject("prices");
                if (pr != null) {
                    TankPlugin.addHistory(c, pr);
                    updateWidget(c, pr, fuel, names, disc);
                    Iterator<String> it = pr.keys();
                    while (it.hasNext()) {
                        String id = it.next();
                        JSONObject s = pr.optJSONObject(id);
                        checked++;
                        if (s == null || !"open".equals(s.optString("status"))) {
                            continue;
                        }
                        Object v = s.opt(fuel);
                        if (!(v instanceof Number)) {
                            continue;
                        }
                        Hit h = new Hit();
                        h.id = id;
                        h.name = names != null ? names.optString(id, "Favorit") : "Favorit";
                        h.raw = ((Number) v).doubleValue();
                        h.disc = disc != null ? disc.optDouble(id, 0) : 0;
                        h.price = h.raw - h.disc;
                        h.dist = -1;
                        JSONArray ll = coords != null ? coords.optJSONArray(id) : null;
                        if (ll != null) {
                            h.lat = ll.optDouble(0, 0);
                            h.lng = ll.optDouble(1, 0);
                        }
                        hits.add(h);
                    }
                }
            } else if (doArea) {
                String url = BASE + "list.php?lat=" + cfg.getDouble("lat") + "&lng=" + cfg.getDouble("lng")
                    + "&rad=" + Math.min(25, Math.max(1, cfg.optDouble("rad", 5))) + "&sort=price&type=" + fuel
                    + "&apikey=" + URLEncoder.encode(key, "UTF-8");
                JSONObject r = new JSONObject(TankPlugin.tkGet(c, url));
                if (!r.optBoolean("ok", false)) {
                    throw new Exception(r.optString("message", "Fehler bei Tankerkoenig"));
                }
                JSONArray st = r.optJSONArray("stations");
                if (st != null) {
                    for (int i = 0; i < st.length(); i++) {
                        JSONObject s = st.getJSONObject(i);
                        checked++;
                        if (!s.optBoolean("isOpen", false) || !(s.opt("price") instanceof Number)) {
                            continue;
                        }
                        Hit h = new Hit();
                        h.id = s.optString("id");
                        String brand = s.optString("brand", "").trim();
                        String nm = s.optString("name", "").trim();
                        h.name = (brand.isEmpty() ? nm : brand) + ", " + s.optString("street", "").trim();
                        h.raw = s.getDouble("price");
                        h.disc = brandDisc(discBrands, brand + " " + nm);
                        h.price = h.raw - h.disc;
                        h.dist = s.optDouble("dist", -1);
                        h.lat = s.optDouble("lat", 0);
                        h.lng = s.optDouble("lng", 0);
                        hits.add(h);
                    }
                }
            }

            // Nur bei neuem Tiefstand melden; Tankstellen, die diesmal nicht geprueft wurden, behalten ihren Stand
            JSONObject notified = new JSONObject(sp.getString("notified", "{}"));
            Hit best = null;
            int newCount = 0;
            for (Hit h : hits) {
                if (h.price > limit + 0.0001) {
                    notified.remove(h.id);
                    continue;
                }
                double last = notified.optDouble(h.id, 99);
                if (h.price < last - 0.0001) {
                    newCount++;
                    if (best == null || h.price < best.price) {
                        best = h;
                    }
                }
                notified.put(h.id, Math.min(last, h.price));
            }
            sp.edit().putString("notified", notified.toString()).apply();

            String msg = checked + " Preise geprueft" + (doFav ? " (Favoriten)" : doArea ? " (Umgebung)" : "");
            if (best != null) {
                String t = fuelName(fuel) + " für " + euro(best.price);
                String text = best.name + (best.dist >= 0 ? String.format(Locale.GERMANY, " (%.1f km)", best.dist) : "")
                    + (best.disc > 0 ? ". An der Säule " + euro(best.raw) + ", mit deinem Rabatt " + euro(best.price) : "")
                    + ". Dein Wunschpreis: " + euro(limit) + "."
                    + (newCount > 1 ? " Insgesamt " + newCount + " Tankstellen darunter." : "");
                String route = (best.lat != 0 || best.lng != 0)
                    ? "https://www.google.com/maps/dir/?api=1&destination=" + best.lat + "," + best.lng : null;
                TankPlugin.notify(c, 100, t, text, TankPlugin.CHANNEL, route);
                sp.edit().putLong("lastHit", System.currentTimeMillis()).putString("lastHitMsg", t + " – " + best.name).apply();
                msg += ", Alarm: " + euro(best.price);
            }
            sp.edit().putLong("lastRun", System.currentTimeMillis()).putString("lastMsg", msg).apply();
            return Result.success();
        } catch (Exception e) {
            sp.edit().putLong("lastRun", System.currentTimeMillis()).putString("lastMsg", "Fehler: " + e.getMessage()).apply();
            return Result.success();
        }
    }
}
