package hu.vetel.app;

import android.Manifest;
import android.app.*;
import android.bluetooth.BluetoothManager;
import android.content.*;
import android.content.pm.PackageManager;
import android.location.LocationManager;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.text.InputFilter;
import android.view.WindowManager;
import android.widget.*;
import hu.vetel.app.core.Mesh;
import java.util.*;

public final class MainActivity extends Activity implements RadioView.Actions {
    private RadioView v;
    private final Handler h = new Handler(Looper.getMainLooper());

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setVolumeControlStream(android.media.AudioManager.STREAM_MUSIC);
        v = new RadioView(this, this);
        v.freq = VetelService.freq(this);
        setContentView(v);
        if (!VetelService.prefs(this).contains("name")) settings(); else power(true);
    }

    @Override protected void onResume() { super.onResume(); h.post(tick); }
    @Override protected void onPause() { super.onPause(); h.removeCallbacks(tick); release(); }

    private String[] needed() {
        List<String> l = new ArrayList<>();
        l.add(Manifest.permission.RECORD_AUDIO);
        if (Build.VERSION.SDK_INT >= 31) {
            l.add(Manifest.permission.BLUETOOTH_SCAN);
            l.add(Manifest.permission.BLUETOOTH_CONNECT);
            l.add(Manifest.permission.BLUETOOTH_ADVERTISE);
        } else {
            l.add(Manifest.permission.ACCESS_FINE_LOCATION);
            l.add(Manifest.permission.ACCESS_COARSE_LOCATION);
        }
        List<String> miss = new ArrayList<>();
        for (String s : l) if (checkSelfPermission(s) != PackageManager.PERMISSION_GRANTED) miss.add(s);
        return miss.toArray(new String[0]);
    }

    private void power(boolean ask) {
        if (VetelService.on != null) return;
        if (needed().length > 0) {
            if (!ask) return;
            List<String> l = new ArrayList<>(Arrays.asList(needed()));
            if (Build.VERSION.SDK_INT >= 33) l.add(Manifest.permission.POST_NOTIFICATIONS);
            requestPermissions(l.toArray(new String[0]), 1);
            return;
        }
        BluetoothManager bm = getSystemService(BluetoothManager.class);
        if (bm != null && bm.getAdapter() != null && !bm.getAdapter().isEnabled())
            try { startActivity(new Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_ENABLE)); } catch (RuntimeException ignored) { }
        startForegroundService(new Intent(this, VetelService.class));
    }

    @Override public void onRequestPermissionsResult(int c, String[] p, int[] r) {
        if (needed().length == 0) { power(false); return; }
        new AlertDialog.Builder(this).setTitle("Engedély kell")
                .setMessage("A Bluetooth és a mikrofon nélkül nem tudsz beszélni a többiekkel. A telefon beállításaiban engedélyezheted.")
                .setPositiveButton("Megnyitás", (d, w) -> startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", getPackageName(), null))))
                .setNegativeButton("Most nem", null).show();
    }

    @Override public void power() {
        if (VetelService.on != null) stopService(new Intent(this, VetelService.class)); else power(true);
    }

    @Override public void tune(int f) {
        if (f == VetelService.freq(this)) return;
        VetelService.prefs(this).edit().putInt("freq", f).apply();
        if (VetelService.on != null) VetelService.on.channelChanged();
    }

    @Override public boolean press() {
        VetelService s = VetelService.on;
        if (s == null) { power(true); return false; }
        return s.voice.press();
    }

    @Override public void release() { if (VetelService.on != null) VetelService.on.voice.release(); }

    @Override public void settings() {
        int m = (int) (24 * getResources().getDisplayMetrics().density);
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(m, m / 2, m, 0);
        TextView t1 = new TextView(this); t1.setText("Neved, ezt látják a többiek");
        EditText name = new EditText(this); name.setSingleLine(); name.setText(VetelService.name(this));
        name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(20)});
        TextView t2 = new TextView(this); t2.setText("Csoportkód, nem kötelező. Nélküle bárki hallhat, aki ugyanerre a frekvenciára áll.");
        EditText code = new EditText(this); code.setSingleLine(); code.setText(VetelService.code(this));
        l.addView(t1); l.addView(name); l.addView(t2); l.addView(code);
        ScrollView sc = new ScrollView(this); sc.addView(l);
        new AlertDialog.Builder(this).setTitle("Beállítások").setView(sc)
                .setPositiveButton("Mentés", (d, w) -> {
                    String n = name.getText().toString().trim();
                    VetelService.prefs(this).edit().putString("name", n.isEmpty() ? Build.MODEL : n)
                            .putString("code", code.getText().toString().trim().toLowerCase(Locale.ROOT)).commit();
                    if (VetelService.on != null) VetelService.on.channelChanged(); else power(true);
                }).setNegativeButton("Mégse", null).show();
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            VetelService s = VetelService.on;
            v.on = s != null;
            if (!v.dragging()) v.freq = VetelService.freq(MainActivity.this);
            if (s == null) {
                v.status = "Kikapcsolva"; v.who = ""; v.people = ""; v.level = 0; v.talking = false;
            } else {
                List<Mesh.Peer> ps = s.mesh.peers(SystemClock.elapsedRealtime());
                v.talking = s.voice.talking();
                v.level = s.voice.level;
                boolean loc = Build.VERSION.SDK_INT >= 31 || Build.VERSION.SDK_INT < 28
                        || getSystemService(LocationManager.class).isLocationEnabled();
                v.status = !s.ble.problem.isEmpty() ? s.ble.problem : !s.voice.problem.isEmpty() ? s.voice.problem
                        : !loc ? "Kapcsold be a helymeghatározást" : ps.isEmpty() ? (s.net.up() ? "Várom a többieket" : "Nincs net, Bluetoothon keresek") : ps.size() + " társ a csatornán";
                int sp = s.voice.jitter.speaker();
                v.who = v.talking ? "Te beszélsz" : sp != 0 ? (s.mesh.nameOf(sp).isEmpty() ? "Valaki" : s.mesh.nameOf(sp)) + " beszél" : s.mesh.kept() > 0 ? "Üzenet megőrizve, leadom, ha lesz valaki" : "Szabad a csatorna";
                StringBuilder b = new StringBuilder();
                for (Mesh.Peer p : ps) b.append(b.length() > 0 ? ", " : "").append(p.name).append(p.net ? "" : p.hops > 0 ? " (Bluetooth, " + p.hops + " közvetítővel)" : " (Bluetooth)");
                v.people = b.toString();
            }
            v.invalidate();
            h.postDelayed(this, 60);
        }
    };
}
