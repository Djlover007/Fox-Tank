package de.foxtank.app;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

// Prueft zweimal am Tag die Auto-Erinnerungen (HU, Oelwechsel, Reifen ...).
public class ReminderWorker extends Worker {

    public ReminderWorker(@NonNull Context c, @NonNull WorkerParameters p) {
        super(c, p);
    }

    @NonNull
    @Override
    public Result doWork() {
        Context c = getApplicationContext();
        SharedPreferences sp = c.getSharedPreferences(TankPlugin.PREFS, Context.MODE_PRIVATE);
        try {
            JSONArray list = new JSONArray(sp.getString("rems", "[]"));
            int km = sp.getInt("km", 0);
            JSONObject done = new JSONObject(sp.getString("rems_notified", "{}"));
            long now = System.currentTimeMillis();
            SimpleDateFormat df = new SimpleDateFormat("dd.MM.yyyy", Locale.GERMANY);
            for (int i = 0; i < list.length(); i++) {
                JSONObject r = list.getJSONObject(i);
                String id = r.optString("id");
                long due = r.optLong("due", 0);
                int dueKm = r.optInt("dueKm", 0);
                int warnDays = r.optInt("warnDays", 7);
                String key = id + "|" + due + "|" + dueKm;
                if (done.optBoolean(key, false)) {
                    continue;
                }
                String text = null;
                if (due > 0 && now >= due - warnDays * 86400000L) {
                    text = (now >= due ? "Fällig seit " : "Fällig am ") + df.format(new Date(due));
                } else if (dueKm > 0 && km > 0 && km >= dueKm - 500) {
                    text = km >= dueKm ? "Fällig – " + dueKm + " km erreicht" : "Bald fällig bei " + dueKm + " km (jetzt " + km + " km)";
                }
                if (text != null) {
                    TankPlugin.notify(c, 200 + (id.hashCode() & 0xff), r.optString("title", "Erinnerung"), text + ". Tippe auf „Erledigt“ in Fox Tank, wenn es gemacht ist.", "service");
                    done.put(key, true);
                }
            }
            sp.edit().putString("rems_notified", done.toString()).apply();
        } catch (Exception e) {
            // ignorieren
        }
        return Result.success();
    }
}
