package hu.vetel.app;

import android.app.*;
import android.bluetooth.BluetoothAdapter;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.os.*;
import hu.vetel.app.core.*;

/** Hatterben is eletben tartja a radiot, zarolt kepernyonel is szol. */
public final class VetelService extends Service {
    static volatile VetelService on;
    Mesh mesh;
    BleNet ble;
    NetLink net;
    Voice voice;
    private PowerManager.WakeLock wake;
    private final Handler h = new Handler(Looper.getMainLooper());

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("vetel", MODE_PRIVATE); }
    static int freq(Context c) { return prefs(c).getInt("freq", 5); }
    static String freqText(int f) { return String.format(java.util.Locale.US, "446.%02d", f); }
    static String name(Context c) { return prefs(c).getString("name", Build.MODEL); }
    static String code(Context c) { return prefs(c).getString("code", ""); }

    private Proto.Channel channel() { return new Proto.Channel(freqText(freq(this)), code(this)); }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("radio", "Rádió", NotificationManager.IMPORTANCE_LOW));
        Notification n = notification();
        if (Build.VERSION.SDK_INT >= 30) startForeground(1, n,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE | ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
        else startForeground(1, n);
        mesh = Mesh.create(channel(), new Mesh.Listener() {
            @Override public void onAudio(int s, int b, int q, short[] p) {
                if (!voice.talking()) voice.jitter.audio(s, b, q, p, SystemClock.elapsedRealtime());
            }
            @Override public void onEnd(int s, int b, int c) { voice.jitter.end(s, b, c); }
            @Override public void onPeersChanged() { }
        });
        voice = new Voice(mesh);
        ble = new BleNet(this, mesh);
        ble.start();
        net = new NetLink(mesh, channel().topic, NetLink.BROKERS, true, SystemClock::elapsedRealtime);
        mesh.addLink(net);
        h.post(pump);
        wake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "vetel:radio");
        wake.acquire(12 * 3600 * 1000L);
        registerReceiver(btState, new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED));
        h.post(presence);
        on = this;
    }

    private Notification notification() {
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent off = PendingIntent.getService(this, 1, new Intent(this, VetelService.class).setAction("off"), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, "radio").setSmallIcon(R.drawable.ic_radio)
                .setContentTitle("Vétel: " + freqText(freq(this))).setContentText("A rádió be van kapcsolva")
                .setContentIntent(open).setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "Kikapcsolás", off).build()).build();
    }

    void channelChanged() {
        voice.release();
        voice.jitter.reset();
        Proto.Channel c = channel();
        mesh.setChannel(c);
        net.retune(c.topic);
        getSystemService(NotificationManager.class).notify(1, notification());
        h.removeCallbacks(presence);
        h.postDelayed(presence, 300);
    }

    private final Runnable pump = new Runnable() {
        @Override public void run() {
            if (!voice.talking() && !voice.jitter.busy()) mesh.pump(SystemClock.elapsedRealtime());
            h.postDelayed(this, mesh.kept() > 0 ? 10 : 200);
        }
    };

    private final Runnable presence = new Runnable() {
        @Override public void run() {
            mesh.sendPresence(name(VetelService.this));
            h.postDelayed(this, 5000);
        }
    };

    private final BroadcastReceiver btState = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            int s = i.getIntExtra(BluetoothAdapter.EXTRA_STATE, 0);
            if (s == BluetoothAdapter.STATE_ON || s == BluetoothAdapter.STATE_OFF) ble.restart();
        }
    };

    @Override public int onStartCommand(Intent i, int f, int id) {
        if (i != null && "off".equals(i.getAction())) stopSelf();
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        on = null;
        h.removeCallbacksAndMessages(null);
        unregisterReceiver(btState);
        voice.close();
        ble.stop();
        net.close();
        if (wake.isHeld()) wake.release();
        super.onDestroy();
    }
}
