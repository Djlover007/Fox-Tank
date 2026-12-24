// Wird vom GitHub-Workflow nach "npx cap add android" ausgefuehrt.
// Kopiert die Java-Dateien ins Android-Projekt, traegt Berechtigungen ein,
// setzt Signierschluessel, Version, WorkManager und Fuchs-Icon.
const fs = require('fs');
const path = require('path');

function findFile(dir, name) {
  if (!fs.existsSync(dir)) return null;
  for (const e of fs.readdirSync(dir, { withFileTypes: true })) {
    const p = path.join(dir, e.name);
    if (e.isDirectory()) { const r = findFile(p, name); if (r) return r; }
    else if (e.name === name) return p;
  }
  return null;
}
function fail(m) { console.error('FEHLER: ' + m); process.exit(1); }

const javaRoot = path.join('android', 'app', 'src', 'main', 'java');
const generated = findFile(javaRoot, 'MainActivity.java');
if (!generated) fail('MainActivity.java im Android-Projekt nicht gefunden');
const dir = path.dirname(generated);
const pkg = (fs.readFileSync(generated, 'utf8').match(/^\s*package\s+([\w.]+)\s*;/m) || [])[1];
if (!pkg) fail('Paketname nicht lesbar');
console.log('Android-Paket: ' + pkg);

for (const f of ['MainActivity.java', 'TankPlugin.java', 'AlarmWorker.java', 'ReminderWorker.java', 'FoxWidget.java', 'UpdatePlugin.java']) {
  const src = fs.readFileSync(f, 'utf8').replace(/^\s*package\s+[\w.]+\s*;/m, 'package ' + pkg + ';');
  fs.writeFileSync(path.join(dir, f), src);
  console.log('kopiert: ' + f);
}

// ---- Manifest ----
const manifest = path.join('android', 'app', 'src', 'main', 'AndroidManifest.xml');
let xml = fs.readFileSync(manifest, 'utf8');
const perms = [
  '<uses-permission android:name="android.permission.INTERNET" />',
  '<uses-permission android:name="android.permission.REQUEST_INSTALL_PACKAGES" />',
  '<uses-permission android:name="android.permission.ACCESS_COARSE_LOCATION" />',
  '<uses-permission android:name="android.permission.ACCESS_FINE_LOCATION" />',
  '<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />'
];
const missing = perms.filter(p => !xml.includes('"' + p.match(/android:name="([^"]+)"/)[1] + '"'));
if (missing.length) xml = xml.replace('</manifest>', missing.map(p => '    ' + p + '\n').join('') + '</manifest>');
if (!xml.includes('<queries>')) {
  xml = xml.replace('</manifest>',
    '    <queries>\n' +
    '        <intent><action android:name="android.intent.action.VIEW" /><data android:scheme="https" /></intent>\n' +
    '        <intent><action android:name="android.intent.action.VIEW" /><data android:scheme="geo" /></intent>\n' +
    '    </queries>\n</manifest>');
}
xml = xml.replace(/(<activity[^>]*?android:name="\.MainActivity"[^>]*?)android:launchMode="[^"]*"/, '$1android:launchMode="singleTask"');
if (!/android:launchMode="singleTask"/.test(xml)) xml = xml.replace(/(<activity[^>]*?android:name="\.MainActivity")/, '$1\n            android:launchMode="singleTask"');
if (!xml.includes('.FoxWidget')) {
  xml = xml.replace('</application>',
    '    <receiver android:name=".FoxWidget" android:exported="false" android:label="Fox Tank">\n' +
    '        <intent-filter><action android:name="android.appwidget.action.APPWIDGET_UPDATE" /></intent-filter>\n' +
    '        <meta-data android:name="android.appwidget.provider" android:resource="@xml/fox_widget_info" />\n' +
    '    </receiver>\n    </application>');
  console.log('Widget eingetragen');
}
// Teilen-Ziel fuer Quittungsfotos + App-Verknuepfungen (App-Symbol lange druecken)
if (!xml.includes('android.app.shortcuts')) {
  const re = /(<activity[^>]*android:name="\.MainActivity"[\s\S]*?)(\s*<\/activity>)/;
  if (!re.test(xml)) fail('MainActivity im Manifest nicht gefunden');
  xml = xml.replace(re, '$1\n' +
    '            <intent-filter>\n' +
    '                <action android:name="android.intent.action.SEND" />\n' +
    '                <category android:name="android.intent.category.DEFAULT" />\n' +
    '                <data android:mimeType="image/*" />\n' +
    '            </intent-filter>\n' +
    '            <meta-data android:name="android.app.shortcuts" android:resource="@xml/shortcuts" />$2');
  console.log('Teilen-Ziel und Verknuepfungen eingetragen');
}
// Texterkennung ueber Google Play-Dienste (haelt die App klein)
if (!xml.includes('com.google.mlkit.vision.DEPENDENCIES')) {
  xml = xml.replace('</application>', '    <meta-data android:name="com.google.mlkit.vision.DEPENDENCIES" android:value="ocr" />\n    </application>');
}
if (!xml.includes('foxupdate')) {
  xml = xml.replace('</application>',
    '    <provider android:name="androidx.core.content.FileProvider" android:authorities="${applicationId}.foxupdate" android:exported="false" android:grantUriPermissions="true">\n' +
    '        <meta-data android:name="android.support.FILE_PROVIDER_PATHS" android:resource="@xml/fox_paths" />\n' +
    '    </provider>\n    </application>');
  console.log('Dateifreigabe eingetragen');
}
fs.writeFileSync(manifest, xml);

const res = path.join('android', 'app', 'src', 'main', 'res');
fs.mkdirSync(path.join(res, 'xml'), { recursive: true });
// ---- Widget + Benachrichtigungs-Symbol ----
fs.writeFileSync(path.join(res, 'xml', 'fox_widget_info.xml'),
  '<?xml version="1.0" encoding="utf-8"?>\n<appwidget-provider xmlns:android="http://schemas.android.com/apk/res/android"\n' +
  '    android:minWidth="180dp" android:minHeight="70dp" android:targetCellWidth="3" android:targetCellHeight="1"\n' +
  '    android:updatePeriodMillis="0" android:initialLayout="@layout/fox_widget" android:resizeMode="horizontal|vertical"\n' +
  '    android:widgetCategory="home_screen" android:description="@string/app_name" />\n');
fs.mkdirSync(path.join(res, 'layout'), { recursive: true });
fs.writeFileSync(path.join(res, 'layout', 'fox_widget.xml'),
  '<?xml version="1.0" encoding="utf-8"?>\n' +
  '<LinearLayout xmlns:android="http://schemas.android.com/apk/res/android" android:id="@+id/w_root"\n' +
  '    android:layout_width="match_parent" android:layout_height="match_parent" android:orientation="vertical"\n' +
  '    android:gravity="center_vertical" android:padding="12dp" android:background="@drawable/fox_widget_bg">\n' +
  '  <TextView android:id="@+id/w_title" android:layout_width="wrap_content" android:layout_height="wrap_content"\n' +
  '      android:text="Fox Tank" android:textColor="#FFB067" android:textSize="12sp" android:textStyle="bold" android:maxLines="1" />\n' +
  '  <TextView android:id="@+id/w_price" android:layout_width="wrap_content" android:layout_height="wrap_content"\n' +
  '      android:text="–" android:textColor="#FFFFFF" android:textSize="28sp" android:textStyle="bold" android:maxLines="1" />\n' +
  '  <LinearLayout android:layout_width="match_parent" android:layout_height="wrap_content" android:orientation="horizontal">\n' +
  '    <TextView android:id="@+id/w_sub" android:layout_width="0dp" android:layout_weight="1" android:layout_height="wrap_content"\n' +
  '        android:textColor="#C9C3BB" android:textSize="12sp" android:maxLines="1" android:ellipsize="end" />\n' +
  '    <TextView android:id="@+id/w_time" android:layout_width="wrap_content" android:layout_height="wrap_content"\n' +
  '        android:textColor="#8A847C" android:textSize="11sp" android:layout_marginStart="6dp" />\n' +
  '  </LinearLayout>\n</LinearLayout>\n');
fs.mkdirSync(path.join(res, 'drawable'), { recursive: true });
fs.writeFileSync(path.join(res, 'drawable', 'fox_widget_bg.xml'),
  '<?xml version="1.0" encoding="utf-8"?>\n<shape xmlns:android="http://schemas.android.com/apk/res/android" android:shape="rectangle">\n' +
  '  <solid android:color="#F2141210" />\n  <corners android:radius="22dp" />\n</shape>\n');
// Fuchskopf mit Tropfen, einfarbig weiss (Android faerbt es selbst)
fs.writeFileSync(path.join(res, 'drawable', 'ic_stat_fox.xml'),
  '<?xml version="1.0" encoding="utf-8"?>\n<vector xmlns:android="http://schemas.android.com/apk/res/android"\n' +
  '    android:width="24dp" android:height="24dp" android:viewportWidth="112" android:viewportHeight="108">\n' +
  '  <path android:fillColor="#FFFFFFFF" android:pathData="M12,10 L38,30 L62,30 L88,10 L93,50 L50,93 L7,50 Z" />\n' +
  '  <path android:fillColor="#FF000000" android:fillAlpha="0" android:pathData="M0,0" />\n' +
  '</vector>\n');
// ---- App-Verknuepfungen ----
const appId = ((fs.readFileSync(path.join('android', 'app', 'build.gradle'), 'utf8').match(/applicationId\s+"([^"]+)"/) || [])[1]) || pkg;
const sc = (id, icon) =>
  '  <shortcut android:shortcutId="' + id + '" android:enabled="true" android:icon="@drawable/' + icon + '"\n' +
  '      android:shortcutShortLabel="@string/sc_' + id + '" android:shortcutLongLabel="@string/sc_' + id + '_long">\n' +
  '    <intent android:action="android.intent.action.VIEW" android:targetPackage="' + appId + '"\n' +
  '        android:targetClass="' + pkg + '.MainActivity" android:data="foxtank://' + id + '" />\n' +
  '  </shortcut>\n';
fs.writeFileSync(path.join(res, 'xml', 'shortcuts.xml'),
  '<?xml version="1.0" encoding="utf-8"?>\n<shortcuts xmlns:android="http://schemas.android.com/apk/res/android">\n' +
  sc('scan', 'ic_sc_scan') + sc('trip', 'ic_sc_trip') + sc('prices', 'ic_sc_prices') + '</shortcuts>\n');
fs.mkdirSync(path.join(res, 'values'), { recursive: true });
fs.writeFileSync(path.join(res, 'values', 'fox_strings.xml'),
  '<?xml version="1.0" encoding="utf-8"?>\n<resources>\n' +
  '    <string name="sc_scan">Quittung scannen</string>\n    <string name="sc_scan_long">Quittung scannen</string>\n' +
  '    <string name="sc_trip">Fahrt eintragen</string>\n    <string name="sc_trip_long">Geschäftliche Fahrt eintragen</string>\n' +
  '    <string name="sc_prices">Preise</string>\n    <string name="sc_prices_long">Günstigste Tankstellen</string>\n' +
  '</resources>\n');
const scIcon = (name, paths) => fs.writeFileSync(path.join(res, 'drawable', name + '.xml'),
  '<?xml version="1.0" encoding="utf-8"?>\n<vector xmlns:android="http://schemas.android.com/apk/res/android"\n' +
  '    android:width="48dp" android:height="48dp" android:viewportWidth="48" android:viewportHeight="48">\n' +
  '  <path android:fillColor="#FFF57C1F" android:pathData="M24,0 A24,24 0 1,1 23.99,0 Z" />\n' +
  '  <group android:translateX="12" android:translateY="12">\n' +
  paths.map(d => '    <path android:strokeColor="#FFFFFFFF" android:strokeWidth="2" android:strokeLineCap="round" android:strokeLineJoin="round" android:fillColor="#00000000" android:pathData="' + d + '" />\n').join('') +
  '  </group>\n</vector>\n');
scIcon('ic_sc_scan', ['M4,8 V5 a1,1 0 0,1 1,-1 h3 M16,4 h3 a1,1 0 0,1 1,1 v3 M20,16 v3 a1,1 0 0,1 -1,1 h-3 M8,20 H5 a1,1 0 0,1 -1,-1 v-3 M7,12 h10']);
scIcon('ic_sc_trip', ['M3,11 L21,3 L13,21 L11,13 Z']);
scIcon('ic_sc_prices', ['M4,21 V5 a2,2 0 0,1 2,-2 h7 a2,2 0 0,1 2,2 v16 M3,21 h13 M7,7 h5 v4 H7 Z', 'M15,9 h2 a2,2 0 0,1 2,2 v6 a1.5,1.5 0 0,0 3,0 V8 l-3,-3']);
fs.writeFileSync(path.join(res, 'xml', 'fox_paths.xml'),
  '<?xml version="1.0" encoding="utf-8"?>\n<paths>\n    <cache-path name="update" path="." />\n</paths>\n');

// ---- Fester Signierschluessel (sonst lehnt Android jedes Update ab) ----
const gradle = path.join('android', 'app', 'build.gradle');
let g = fs.readFileSync(gradle, 'utf8');
fs.writeFileSync(path.join('android', 'app', 'fox-debug.keystore'),
  Buffer.from(fs.readFileSync('fox-debug.keystore.b64', 'utf8').replace(/\s+/g, ''), 'base64'));
if (!g.includes('fox-debug.keystore')) {
  const block =
    'android {\n' +
    '    signingConfigs {\n' +
    '        debug {\n' +
    "            storeFile file('fox-debug.keystore')\n" +
    "            storePassword 'android'\n" +
    "            keyAlias 'androiddebugkey'\n" +
    "            keyPassword 'android'\n" +
    '        }\n' +
    '    }\n';
  const g2 = g.replace(/^android\s*\{\s*\n/m, block);
  if (g2 === g) fail('android { } in build.gradle nicht gefunden');
  g = g2;
  console.log('Signierschluessel fest eingetragen');
}
const bn = process.env.BUILD_NUMBER;
if (bn) {
  const g2 = g.replace(/versionCode\s+\d+/, 'versionCode ' + bn).replace(/versionName\s+"[^"]*"/, 'versionName "1.' + bn + '"');
  if (g2 === g) fail('versionCode in build.gradle nicht gefunden');
  g = g2;
  console.log('Version: ' + bn);
}
if (!g.includes('work-runtime')) {
  const g2 = g.replace(/^dependencies\s*\{\s*\n/m,
    'dependencies {\n' +
    "    implementation 'androidx.work:work-runtime:2.9.1'\n" +
    "    implementation 'com.google.android.gms:play-services-mlkit-text-recognition:19.0.1'\n");
  if (g2 === g) fail('dependencies { } in build.gradle nicht gefunden');
  g = g2;
  console.log('WorkManager eingetragen');
}
fs.writeFileSync(gradle, g);

// ---- Fuchs-Icon ----
if (!fs.existsSync('icons')) fail('Ordner "icons" fehlt (make-icons.py)');
for (const d of fs.readdirSync('icons', { withFileTypes: true })) {
  if (!d.isDirectory()) continue;
  const to = path.join(res, d.name);
  fs.mkdirSync(to, { recursive: true });
  for (const f of fs.readdirSync(path.join('icons', d.name))) fs.copyFileSync(path.join('icons', d.name, f), path.join(to, f));
}
fs.mkdirSync(path.join(res, 'values'), { recursive: true });
fs.writeFileSync(path.join(res, 'values', 'fox_colors.xml'),
  '<?xml version="1.0" encoding="utf-8"?>\n<resources>\n    <color name="fox_icon_bg">#111114</color>\n</resources>\n');
const adaptive =
  '<?xml version="1.0" encoding="utf-8"?>\n' +
  '<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n' +
  '    <background android:drawable="@color/fox_icon_bg"/>\n' +
  '    <foreground android:drawable="@mipmap/ic_launcher_foreground"/>\n' +
  '</adaptive-icon>\n';
fs.mkdirSync(path.join(res, 'mipmap-anydpi-v26'), { recursive: true });
fs.writeFileSync(path.join(res, 'mipmap-anydpi-v26', 'ic_launcher.xml'), adaptive);
fs.writeFileSync(path.join(res, 'mipmap-anydpi-v26', 'ic_launcher_round.xml'), adaptive);
console.log('OK: Fox Tank eingerichtet');
