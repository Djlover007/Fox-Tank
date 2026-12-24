package de.foxtank.app;

import android.Manifest;
import android.app.Activity;
import android.graphics.Matrix;
import android.media.ExifInterface;
import androidx.activity.result.ActivityResult;
import com.getcapacitor.annotation.ActivityCallback;
import java.io.FileInputStream;
import java.util.Locale;
import java.util.Random;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Rect;
import com.getcapacitor.JSArray;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.latin.TextRecognizerOptions;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.Iterator;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.net.Uri;
import android.provider.MediaStore;
import android.util.Base64;
import androidx.core.content.FileProvider;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;
import androidx.work.Constraints;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.TimeUnit;

// Fox Tank: Abrufe ohne CORS, Standort, Preis-Alarm im Hintergrund.
@CapacitorPlugin(name = "Tank")
public class TankPlugin extends Plugin {

    static final String PREFS = "fox_tank";
    static final String CHANNEL = "preis_alarm";
    static final String WORK = "fox_tank_alarm";

    // ---------- Netz ----------
    static String httpGet(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(15000);
            c.setReadTimeout(20000);
            c.setRequestProperty("User-Agent", "FoxTank/1.0 (Android; github.com/Djlover007/Fox-Tank)");
            c.setRequestProperty("Accept-Language", "de-DE,de;q=0.9");
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            if (in != null) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) {
                    bo.write(buf, 0, n);
                }
                in.close();
            }
            String body = bo.toString("UTF-8");
            if (code >= 400) {
                throw new Exception("HTTP " + code + (body.length() > 0 ? ": " + body.substring(0, Math.min(160, body.length())) : ""));
            }
            return body;
        } finally {
            c.disconnect();
        }
    }

    // ---------- Tankerkoenig: hoechstens 1 Abfrage pro Minute (App + Hintergrund zusammen) ----------
    static final long TK_GAP = 61000L;
    static final Object TK_LOCK = new Object();

    static long tkWaitMs(Context c) {
        long last = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong("tk_last", 0);
        long w = last + TK_GAP - System.currentTimeMillis();
        if (w > TK_GAP) {
            w = TK_GAP; // Uhr wurde zurueckgestellt
        }
        return Math.max(0, w);
    }

    static String tkGet(Context c, String url) throws Exception {
        synchronized (TK_LOCK) {
            long w = tkWaitMs(c);
            if (w > 0) {
                Thread.sleep(w);
            }
            c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong("tk_last", System.currentTimeMillis()).commit();
            return httpGet(url);
        }
    }

    @PluginMethod
    public void tkWait(PluginCall call) {
        JSObject r = new JSObject();
        r.put("ms", tkWaitMs(getContext()));
        call.resolve(r);
    }

    @PluginMethod
    public void get(final PluginCall call) {
        final String url = call.getString("url", "");
        if (url == null || !url.startsWith("https://")) {
            call.reject("Ungueltige Adresse");
            return;
        }
        final boolean tk = url.contains("tankerkoenig.de");
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    JSObject r = new JSObject();
                    r.put("body", tk ? tkGet(getContext(), url) : httpGet(url));
                    call.resolve(r);
                } catch (Exception e) {
                    call.reject(String.valueOf(e.getMessage()));
                }
            }
        }).start();
    }

    // ---------- Standort ----------
    private boolean hasLoc() {
        Context c = getContext();
        return ContextCompat.checkSelfPermission(c, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            || ContextCompat.checkSelfPermission(c, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    @PluginMethod
    public void locate(final PluginCall call) {
        if (!hasLoc()) {
            if (getActivity() != null) {
                getActivity().requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, 4712);
            }
            call.reject("permission");
            return;
        }
        final LocationManager lm = (LocationManager) getContext().getSystemService(Context.LOCATION_SERVICE);
        if (lm == null) {
            call.reject("Kein Standortdienst");
            return;
        }
        Location best = null;
        try {
            for (String p : lm.getProviders(true)) {
                Location l = lm.getLastKnownLocation(p);
                if (l != null && (best == null || l.getTime() > best.getTime())) {
                    best = l;
                }
            }
        } catch (SecurityException e) {
            // ignorieren
        }
        if (best != null && System.currentTimeMillis() - best.getTime() < 10 * 60 * 1000) {
            resolveLoc(call, best);
            return;
        }
        final Location fallback = best;
        final boolean[] done = {false};
        final Handler h = new Handler(Looper.getMainLooper());
        final LocationListener ls = new LocationListener() {
            @Override
            public void onLocationChanged(Location l) {
                if (done[0]) {
                    return;
                }
                done[0] = true;
                try {
                    lm.removeUpdates(this);
                } catch (Exception e) {
                    // ignorieren
                }
                resolveLoc(call, l);
            }

            @Override
            public void onStatusChanged(String p, int s, Bundle b) {
            }

            @Override
            public void onProviderEnabled(String p) {
            }

            @Override
            public void onProviderDisabled(String p) {
            }
        };
        h.post(new Runnable() {
            @Override
            public void run() {
                try {
                    boolean any = false;
                    if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                        lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 0, 0, ls, Looper.getMainLooper());
                        any = true;
                    }
                    if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                        lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 0, 0, ls, Looper.getMainLooper());
                        any = true;
                    }
                    if (!any) {
                        done[0] = true;
                        if (fallback != null) {
                            resolveLoc(call, fallback);
                        } else {
                            call.reject("Standort ist am Handy ausgeschaltet");
                        }
                    }
                } catch (SecurityException e) {
                    done[0] = true;
                    call.reject("permission");
                }
            }
        });
        h.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (done[0]) {
                    return;
                }
                done[0] = true;
                try {
                    lm.removeUpdates(ls);
                } catch (Exception e) {
                    // ignorieren
                }
                if (fallback != null) {
                    resolveLoc(call, fallback);
                } else {
                    call.reject("Kein Standort gefunden");
                }
            }
        }, 20000);
    }

    private void resolveLoc(PluginCall call, Location l) {
        JSObject r = new JSObject();
        r.put("lat", l.getLatitude());
        r.put("lng", l.getLongitude());
        r.put("acc", l.getAccuracy());
        call.resolve(r);
    }

    // ---------- Benachrichtigungen ----------
    static void ensureChannel(Context c) {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null && nm.getNotificationChannel(CHANNEL) == null) {
                NotificationChannel ch = new NotificationChannel(CHANNEL, "Preis-Alarm", NotificationManager.IMPORTANCE_HIGH);
                ch.setDescription("Meldet, wenn Sprit unter deinen Wunschpreis faellt");
                nm.createNotificationChannel(ch);
            }
            if (nm != null && nm.getNotificationChannel("service") == null) {
                NotificationChannel ch2 = new NotificationChannel("service", "Auto-Erinnerungen", NotificationManager.IMPORTANCE_DEFAULT);
                ch2.setDescription("HU, Oelwechsel, Reifenwechsel");
                nm.createNotificationChannel(ch2);
            }
        }
    }

    static int statIcon(Context c) {
        int id = c.getResources().getIdentifier("ic_stat_fox", "drawable", c.getPackageName());
        return id != 0 ? id : android.R.drawable.ic_dialog_info;
    }

    static boolean canNotify(Context c) {
        if (Build.VERSION.SDK_INT >= 33
            && ContextCompat.checkSelfPermission(c, "android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
            return false;
        }
        return NotificationManagerCompat.from(c).areNotificationsEnabled();
    }

    static void notify(Context c, int id, String title, String text) {
        notify(c, id, title, text, CHANNEL);
    }

    static void notify(Context c, int id, String title, String text, String channel) {
        notify(c, id, title, text, channel, null);
    }

    static void notify(Context c, int id, String title, String text, String channel, String routeUrl) {
        ensureChannel(c);
        if (!canNotify(c)) {
            return;
        }
        Intent open = new Intent(c, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int fl = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent pi = PendingIntent.getActivity(c, 0, open, fl);
        NotificationCompat.Builder b = new NotificationCompat.Builder(c, channel)
            .setSmallIcon(statIcon(c))
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
            .setColor(0xFFE8640C)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pi);
        if (routeUrl != null) {
            Intent nav = new Intent(Intent.ACTION_VIEW, Uri.parse(routeUrl));
            nav.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            b.addAction(0, "Route starten", PendingIntent.getActivity(c, 1000 + id, nav, fl));
            b.addAction(0, "Fox Tank öffnen", pi);
        }
        try {
            NotificationManagerCompat.from(c).notify(id, b.build());
        } catch (SecurityException e) {
            // keine Erlaubnis
        }
    }

    @PluginMethod
    public void notifyState(PluginCall call) {
        JSObject r = new JSObject();
        r.put("allowed", canNotify(getContext()));
        call.resolve(r);
    }

    @PluginMethod
    public void askNotify(PluginCall call) {
        Context c = getContext();
        if (Build.VERSION.SDK_INT >= 33
            && ContextCompat.checkSelfPermission(c, "android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED
            && getActivity() != null) {
            getActivity().requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 4711);
        } else if (!NotificationManagerCompat.from(c).areNotificationsEnabled()) {
            try {
                Intent i = new Intent("android.settings.APP_NOTIFICATION_SETTINGS");
                i.putExtra("android.provider.extra.APP_PACKAGE", c.getPackageName());
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                c.startActivity(i);
            } catch (Exception e) {
                // ignorieren
            }
        }
        JSObject r = new JSObject();
        r.put("allowed", canNotify(c));
        call.resolve(r);
    }

    @PluginMethod
    public void testNotify(PluginCall call) {
        if (!canNotify(getContext())) {
            call.reject("Benachrichtigungen sind nicht erlaubt");
            return;
        }
        notify(getContext(), 1, "Fox Tank", "So sieht dein Preis-Alarm aus. Alles bereit!");
        call.resolve();
    }

    // ---------- Preis-Alarm ----------
    // config: JSON-Text mit key, fuel, limit, ids, names, lat, lng, rad, area, quiet, interval
    @PluginMethod
    public void setAlarm(PluginCall call) {
        Context c = getContext();
        boolean on = Boolean.TRUE.equals(call.getBoolean("on", false));
        String cfg = call.getString("config", "{}");
        int interval = call.getInt("interval", 30);
        if (interval < 15) {
            interval = 15;
        }
        SharedPreferences sp = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String old = sp.getString("config", "");
        SharedPreferences.Editor ed = sp.edit().putString("config", cfg).putBoolean("on", on);
        if (!cfg.equals(old)) {
            ed.putString("notified", "{}");
        }
        ed.apply();
        WorkManager wm = WorkManager.getInstance(c);
        if (!on) {
            wm.cancelUniqueWork(WORK);
            call.resolve();
            return;
        }
        ensureChannel(c);
        Constraints cons = new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build();
        PeriodicWorkRequest req = new PeriodicWorkRequest.Builder(AlarmWorker.class, interval, TimeUnit.MINUTES)
            .setConstraints(cons)
            .setInitialDelay(2 + new Random().nextInt(6), TimeUnit.MINUTES)
            .build();
        int lastInt = sp.getInt("interval", -1);
        wm.enqueueUniquePeriodicWork(WORK, lastInt == interval ? ExistingPeriodicWorkPolicy.KEEP : ExistingPeriodicWorkPolicy.UPDATE, req);
        sp.edit().putInt("interval", interval).apply();
        call.resolve();
    }

    @PluginMethod
    public void checkNow(PluginCall call) {
        Constraints cons = new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build();
        WorkManager.getInstance(getContext()).enqueue(new OneTimeWorkRequest.Builder(AlarmWorker.class).setConstraints(cons).build());
        call.resolve();
    }

    @PluginMethod
    public void alarmState(PluginCall call) {
        SharedPreferences sp = getContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        JSObject r = new JSObject();
        r.put("on", sp.getBoolean("on", false));
        r.put("lastRun", sp.getLong("lastRun", 0));
        r.put("lastMsg", sp.getString("lastMsg", ""));
        r.put("lastHit", sp.getLong("lastHit", 0));
        r.put("lastHitMsg", sp.getString("lastHitMsg", ""));
        r.put("allowed", canNotify(getContext()));
        call.resolve(r);
    }

    // ---------- Dateien (Sicherung, PDF, CSV) ----------
    private static String safeName(String n) {
        String s = n == null ? "FoxTank.dat" : n.replaceAll("[\\\\/:*?\"<>|]", "_");
        return s.isEmpty() ? "FoxTank.dat" : s;
    }

    @PluginMethod
    public void saveFile(final PluginCall call) {
        final String name = safeName(call.getString("name"));
        final String mime = call.getString("mime", "application/octet-stream");
        final String data = call.getString("data", "");
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    byte[] bytes = Base64.decode(data, Base64.DEFAULT);
                    String where;
                    if (Build.VERSION.SDK_INT >= 29) {
                        ContentResolver cr = getContext().getContentResolver();
                        ContentValues v = new ContentValues();
                        v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                        v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
                        v.put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/Fox Tank");
                        v.put(MediaStore.MediaColumns.IS_PENDING, 1);
                        Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                        if (uri == null) {
                            throw new Exception("Datei konnte nicht angelegt werden");
                        }
                        OutputStream os = cr.openOutputStream(uri);
                        if (os == null) {
                            throw new Exception("Datei konnte nicht geschrieben werden");
                        }
                        os.write(bytes);
                        os.close();
                        v.clear();
                        v.put(MediaStore.MediaColumns.IS_PENDING, 0);
                        cr.update(uri, v, null, null);
                        where = "Download/Fox Tank";
                    } else {
                        File dir = getContext().getExternalFilesDir(null);
                        if (dir == null) {
                            dir = getContext().getFilesDir();
                        }
                        File f = new File(dir, name);
                        FileOutputStream fo = new FileOutputStream(f);
                        fo.write(bytes);
                        fo.close();
                        where = f.getAbsolutePath();
                    }
                    JSObject r = new JSObject();
                    r.put("where", where);
                    call.resolve(r);
                } catch (Exception e) {
                    call.reject(String.valueOf(e.getMessage()));
                }
            }
        }).start();
    }

    @PluginMethod
    public void shareFile(final PluginCall call) {
        final String name = safeName(call.getString("name"));
        final String mime = call.getString("mime", "application/octet-stream");
        final String data = call.getString("data", "");
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    File dir = new File(getContext().getCacheDir(), "share");
                    dir.mkdirs();
                    File f = new File(dir, name);
                    FileOutputStream fo = new FileOutputStream(f);
                    fo.write(Base64.decode(data, Base64.DEFAULT));
                    fo.close();
                    Uri uri = FileProvider.getUriForFile(getContext(), getContext().getPackageName() + ".fileprovider", f);
                    Intent send = new Intent(Intent.ACTION_SEND);
                    send.setType(mime);
                    send.putExtra(Intent.EXTRA_STREAM, uri);
                    send.putExtra(Intent.EXTRA_SUBJECT, name);
                    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    Intent ch = Intent.createChooser(send, "Teilen");
                    ch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    getContext().startActivity(ch);
                    call.resolve();
                } catch (Exception e) {
                    call.reject(String.valueOf(e.getMessage()));
                }
            }
        }).start();
    }

    // ---------- Texterkennung (Quittung) ----------
    @PluginMethod
    public void ocr(final PluginCall call) {
        String data = call.getString("data", "");
        if (data == null) {
            data = "";
        }
        int comma = data.indexOf(',');
        if (data.startsWith("data:") && comma > 0) {
            data = data.substring(comma + 1);
        }
        Bitmap bm;
        try {
            byte[] b = Base64.decode(data, Base64.DEFAULT);
            bm = BitmapFactory.decodeByteArray(b, 0, b.length);
        } catch (Exception e) {
            bm = null;
        }
        if (bm == null) {
            call.reject("Bild nicht lesbar");
            return;
        }
        try {
            TextRecognizer rec = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS);
            rec.process(InputImage.fromBitmap(bm, 0))
                .addOnSuccessListener(t -> {
                    JSArray lines = new JSArray();
                    for (Text.TextBlock bl : t.getTextBlocks()) {
                        for (Text.Line ln : bl.getLines()) {
                            JSObject o = new JSObject();
                            o.put("t", ln.getText());
                            Rect r = ln.getBoundingBox();
                            if (r != null) {
                                o.put("x", r.left);
                                o.put("y", r.top);
                                o.put("h", r.height());
                                o.put("w", r.width());
                            }
                            lines.put(o);
                        }
                    }
                    JSObject res = new JSObject();
                    res.put("text", t.getText());
                    res.put("lines", lines);
                    call.resolve(res);
                })
                .addOnFailureListener(e -> call.reject(ocrError(e)));
        } catch (Exception e) {
            call.reject(ocrError(e));
        }
    }

    static String ocrError(Exception e) {
        String m = String.valueOf(e.getMessage());
        String l = m.toLowerCase(Locale.ROOT);
        if (l.contains("download") || l.contains("waiting") || l.contains("module")) {
            return "model: Die Texterkennung wird gerade einmalig von Google Play geladen.";
        }
        return "Texterkennung fehlgeschlagen: " + m;
    }

    // Laedt die Texterkennung (Google Play-Dienste) schon vorab, damit der erste Scan klappt
    @PluginMethod
    public void ocrWarm(final PluginCall call) {
        try {
            Bitmap bm = Bitmap.createBitmap(64, 32, Bitmap.Config.ARGB_8888);
            bm.eraseColor(0xFFFFFFFF);
            TextRecognizer rec = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS);
            rec.process(InputImage.fromBitmap(bm, 0))
                .addOnSuccessListener(t -> call.resolve())
                .addOnFailureListener(e -> call.reject(ocrError(e)));
        } catch (Exception e) {
            call.reject(ocrError(e));
        }
    }

    // ---------- Bilder: verkleinern, drehen, als JPEG ----------
    interface StreamSource {
        InputStream open() throws Exception;
    }

    static String toDataUrl(StreamSource src) throws Exception {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        InputStream in = src.open();
        BitmapFactory.decodeStream(in, null, o);
        in.close();
        int w = o.outWidth;
        int h = o.outHeight;
        if (w <= 0 || h <= 0) {
            throw new Exception("Das ist kein Bild");
        }
        int sample = 1;
        while (Math.max(w, h) / (sample * 2) >= 1600) {
            sample *= 2;
        }
        BitmapFactory.Options o2 = new BitmapFactory.Options();
        o2.inSampleSize = sample;
        in = src.open();
        Bitmap bm = BitmapFactory.decodeStream(in, null, o2);
        in.close();
        if (bm == null) {
            throw new Exception("Bild nicht lesbar");
        }
        int rot = 0;
        if (Build.VERSION.SDK_INT >= 24) {
            try {
                in = src.open();
                ExifInterface ex = new ExifInterface(in);
                in.close();
                int or = ex.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
                if (or == ExifInterface.ORIENTATION_ROTATE_90) {
                    rot = 90;
                } else if (or == ExifInterface.ORIENTATION_ROTATE_180) {
                    rot = 180;
                } else if (or == ExifInterface.ORIENTATION_ROTATE_270) {
                    rot = 270;
                }
            } catch (Exception e) {
                // ohne Drehung weiter
            }
        }
        float scale = Math.min(1f, 1600f / Math.max(bm.getWidth(), bm.getHeight()));
        if (scale < 1f || rot != 0) {
            Matrix m = new Matrix();
            if (scale < 1f) {
                m.postScale(scale, scale);
            }
            if (rot != 0) {
                m.postRotate(rot);
            }
            Bitmap b2 = Bitmap.createBitmap(bm, 0, 0, bm.getWidth(), bm.getHeight(), m, true);
            if (b2 != bm) {
                bm.recycle();
                bm = b2;
            }
        }
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        bm.compress(Bitmap.CompressFormat.JPEG, 75, bo);
        bm.recycle();
        return "data:image/jpeg;base64," + Base64.encodeToString(bo.toByteArray(), Base64.NO_WRAP);
    }

    // ---------- Kamera direkt (fuer Quittung scannen) ----------
    private String camPath = null;

    @PluginMethod
    public void takePhoto(PluginCall call) {
        try {
            File dir = new File(getContext().getCacheDir(), "cam");
            dir.mkdirs();
            File f = new File(dir, "beleg-" + System.currentTimeMillis() + ".jpg");
            Uri uri = FileProvider.getUriForFile(getContext(), getContext().getPackageName() + ".fileprovider", f);
            Intent i = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
            i.putExtra(MediaStore.EXTRA_OUTPUT, uri);
            i.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            camPath = f.getAbsolutePath();
            getContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("cam_path", camPath).apply();
            startActivityForResult(call, i, "photoResult");
        } catch (Exception e) {
            call.reject("Kamera nicht verfuegbar: " + e.getMessage());
        }
    }

    @ActivityCallback
    private void photoResult(final PluginCall call, ActivityResult result) {
        if (call == null) {
            return;
        }
        if (result.getResultCode() != Activity.RESULT_OK) {
            call.reject("cancel");
            return;
        }
        final String p = camPath != null ? camPath : getContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("cam_path", null);
        if (p == null) {
            call.reject("Foto nicht gefunden");
            return;
        }
        new Thread(() -> {
            try {
                String d = toDataUrl(() -> new FileInputStream(p));
                new File(p).delete();
                JSObject r = new JSObject();
                r.put("data", d);
                call.resolve(r);
            } catch (Exception e) {
                call.reject("Foto nicht lesbar: " + e.getMessage());
            }
        }).start();
    }

    // ---------- Start ueber App-Verknuepfung oder geteiltes Bild ----------
    @Override
    public void load() {
        try {
            if (getActivity() != null) {
                handleIntent(getActivity().getIntent());
            }
        } catch (Exception e) {
            // ignorieren
        }
    }

    @Override
    protected void handleOnNewIntent(Intent intent) {
        super.handleOnNewIntent(intent);
        handleIntent(intent);
    }

    private void handleIntent(final Intent intent) {
        if (intent == null || intent.getBooleanExtra("fox_done", false)) {
            return;
        }
        String action = intent.getAction();
        Uri data = intent.getData();
        if (Intent.ACTION_VIEW.equals(action) && data != null && "foxtank".equals(data.getScheme())) {
            intent.putExtra("fox_done", true);
            JSObject o = new JSObject();
            o.put("action", data.getHost());
            notifyListeners("launch", o, true);
        } else if (Intent.ACTION_SEND.equals(action) && intent.getType() != null && intent.getType().startsWith("image/")) {
            intent.putExtra("fox_done", true);
            final Uri u = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (u == null) {
                return;
            }
            new Thread(() -> {
                JSObject o = new JSObject();
                try {
                    o.put("data", toDataUrl(() -> getContext().getContentResolver().openInputStream(u)));
                    o.put("action", "image");
                } catch (Exception e) {
                    o.put("action", "imageError");
                    o.put("error", String.valueOf(e.getMessage()));
                }
                notifyListeners("launch", o, true);
            }).start();
        }
    }

    // ---------- Preisverlauf ----------
    // hist: {"stationId": [[minuten, e5, e10, diesel], ...]}, max. 35 Tage
    static synchronized void addHistory(Context c, JSONObject prices) {
        try {
            SharedPreferences sp = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            JSONObject h = new JSONObject(sp.getString("hist", "{}"));
            long now = System.currentTimeMillis() / 60000L;
            long cut = now - 35L * 24 * 60;
            Iterator<String> it = prices.keys();
            while (it.hasNext()) {
                String id = it.next();
                JSONObject p = prices.optJSONObject(id);
                if (p == null || !"open".equals(p.optString("status"))) {
                    continue;
                }
                JSONArray old = h.optJSONArray(id);
                JSONArray arr = new JSONArray();
                long lastT = -1;
                if (old != null) {
                    for (int i = 0; i < old.length(); i++) {
                        JSONArray pt = old.optJSONArray(i);
                        if (pt != null && pt.optLong(0) >= cut) {
                            arr.put(pt);
                            lastT = pt.optLong(0);
                        }
                    }
                }
                if (lastT >= 0 && now - lastT < 10) {
                    continue;
                }
                JSONArray pt = new JSONArray();
                pt.put(now);
                pt.put(p.opt("e5") instanceof Number ? p.optDouble("e5") : 0);
                pt.put(p.opt("e10") instanceof Number ? p.optDouble("e10") : 0);
                pt.put(p.opt("diesel") instanceof Number ? p.optDouble("diesel") : 0);
                arr.put(pt);
                while (arr.length() > 2000) {
                    arr.remove(0);
                }
                h.put(id, arr);
            }
            sp.edit().putString("hist", h.toString()).apply();
        } catch (Exception e) {
            // ignorieren
        }
    }

    @PluginMethod
    public void addHist(PluginCall call) {
        try {
            addHistory(getContext(), new JSONObject(call.getString("prices", "{}")));
        } catch (Exception e) {
            // ignorieren
        }
        call.resolve();
    }

    @PluginMethod
    public void getHist(PluginCall call) {
        SharedPreferences sp = getContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        JSObject r = new JSObject();
        r.put("hist", sp.getString("hist", "{}"));
        call.resolve(r);
    }

    // ---------- Widget ----------
    @PluginMethod
    public void setWidget(PluginCall call) {
        Context c = getContext();
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("w_title", call.getString("title", "Fox Tank"))
            .putString("w_price", call.getString("price", "–"))
            .putString("w_sub", call.getString("sub", ""))
            .putLong("w_time", System.currentTimeMillis())
            .apply();
        FoxWidget.pushAll(c);
        call.resolve();
    }

    // ---------- Erinnerungen (HU, Oelwechsel, Reifen) ----------
    @PluginMethod
    public void setReminders(PluginCall call) {
        Context c = getContext();
        String list = call.getString("list", "[]");
        int km = call.getInt("km", 0);
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("rems", list).putInt("km", km).apply();
        WorkManager wm = WorkManager.getInstance(c);
        boolean any = false;
        try {
            any = new JSONArray(list).length() > 0;
        } catch (Exception e) {
            // ignorieren
        }
        if (!any) {
            wm.cancelUniqueWork("fox_tank_rem");
        } else {
            ensureChannel(c);
            PeriodicWorkRequest req = new PeriodicWorkRequest.Builder(ReminderWorker.class, 12, TimeUnit.HOURS)
                .setInitialDelay(1, TimeUnit.MINUTES).build();
            wm.enqueueUniquePeriodicWork("fox_tank_rem", ExistingPeriodicWorkPolicy.KEEP, req);
        }
        call.resolve();
    }
}
