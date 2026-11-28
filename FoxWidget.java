package de.foxtank.app;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.widget.RemoteViews;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

// Startbildschirm-Widget: guenstigster Preis deiner Favoriten
public class FoxWidget extends AppWidgetProvider {

    @Override
    public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        for (int id : ids) {
            m.updateAppWidget(id, views(c));
        }
    }

    static int res(Context c, String type, String name) {
        return c.getResources().getIdentifier(name, type, c.getPackageName());
    }

    static RemoteViews views(Context c) {
        SharedPreferences sp = c.getSharedPreferences(TankPlugin.PREFS, Context.MODE_PRIVATE);
        RemoteViews v = new RemoteViews(c.getPackageName(), res(c, "layout", "fox_widget"));
        long t = sp.getLong("w_time", 0);
        v.setTextViewText(res(c, "id", "w_title"), sp.getString("w_title", "Fox Tank"));
        v.setTextViewText(res(c, "id", "w_price"), sp.getString("w_price", "–"));
        v.setTextViewText(res(c, "id", "w_sub"), t == 0 ? "Öffne Fox Tank und merke dir Favoriten" : sp.getString("w_sub", ""));
        v.setTextViewText(res(c, "id", "w_time"), t == 0 ? "" : "Stand " + new SimpleDateFormat("HH:mm", Locale.GERMANY).format(new Date(t)));
        Intent open = new Intent(c, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int fl = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        v.setOnClickPendingIntent(res(c, "id", "w_root"), PendingIntent.getActivity(c, 7, open, fl));
        return v;
    }

    static void pushAll(Context c) {
        try {
            AppWidgetManager m = AppWidgetManager.getInstance(c);
            int[] ids = m.getAppWidgetIds(new ComponentName(c, FoxWidget.class));
            if (ids != null && ids.length > 0) {
                RemoteViews v = views(c);
                for (int id : ids) {
                    m.updateAppWidget(id, v);
                }
            }
        } catch (Exception e) {
            // ignorieren
        }
    }
}
