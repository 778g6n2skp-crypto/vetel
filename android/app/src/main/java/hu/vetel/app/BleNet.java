package hu.vetel.app;

import android.annotation.SuppressLint;
import android.bluetooth.*;
import android.bluetooth.le.*;
import android.content.Context;
import android.os.*;
import android.util.Log;
import hu.vetel.app.core.Mesh;
import java.util.*;

/** Bluetooth LE: minden telefon egyszerre hirdet, keres, fogad es kapcsolodik. Minden muvelet a sajat szalan fut. */
@SuppressLint("MissingPermission")
@SuppressWarnings("deprecation")
final class BleNet {
    static final UUID SERVICE = UUID.fromString("7E7E1A01-446A-4C5B-9D1E-5645544C0001");
    static final UUID CHAR = UUID.fromString("7E7E1A01-446A-4C5B-9D1E-5645544C0002");
    static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    private static final String T = "Vetel";
    private static final int MAX_CLIENTS = 5, MAX_QUEUE = 80;

    private final Context ctx;
    private final Mesh mesh;
    private final BluetoothManager bm;
    private final HandlerThread thread = new HandlerThread("ble");
    private final Handler h;
    private BluetoothGattServer server;
    private BluetoothGattCharacteristic serverChar;
    private BluetoothLeScanner scanner;
    private BluetoothLeAdvertiser advertiser;
    private final Map<String, ServerLink> incoming = new HashMap<>();
    private final Map<String, ClientLink> outgoing = new HashMap<>();
    private final Map<String, Integer> known = new HashMap<>();
    private final Map<String, Long> retryAt = new HashMap<>();
    private boolean running;
    volatile String problem = "";

    BleNet(Context c, Mesh m) {
        ctx = c.getApplicationContext();
        mesh = m;
        bm = (BluetoothManager) c.getSystemService(Context.BLUETOOTH_SERVICE);
        thread.start();
        h = new Handler(thread.getLooper());
    }

    void start() { h.post(this::open); }
    void restart() { h.post(() -> { close(); open(); }); }
    void stop() { h.post(() -> { close(); thread.quitSafely(); }); }

    private void open() {
        if (running) return;
        BluetoothAdapter ad = bm == null ? null : bm.getAdapter();
        if (ad == null) { problem = "Ez a telefon nem tud Bluetooth LE-t"; return; }
        if (!ad.isEnabled()) { problem = "Kapcsold be a Bluetootht"; return; }
        try {
            server = bm.openGattServer(ctx, serverCb);
            if (server == null) { problem = "A Bluetooth nem indult el"; h.postDelayed(this::open, 3000); return; }
            running = true;
            problem = "";
            BluetoothGattService s = new BluetoothGattService(SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY);
            serverChar = new BluetoothGattCharacteristic(CHAR,
                    BluetoothGattCharacteristic.PROPERTY_WRITE | BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE
                            | BluetoothGattCharacteristic.PROPERTY_NOTIFY, BluetoothGattCharacteristic.PERMISSION_WRITE);
            serverChar.addDescriptor(new BluetoothGattDescriptor(CCCD,
                    BluetoothGattDescriptor.PERMISSION_READ | BluetoothGattDescriptor.PERMISSION_WRITE));
            s.addCharacteristic(serverChar);
            server.addService(s);
            advertiser = ad.getBluetoothLeAdvertiser();
            if (advertiser == null) problem = "Ez a telefon csak csatlakozni tud, hirdetni nem";
            scanner = ad.getBluetoothLeScanner();
            scan();
        } catch (SecurityException e) {
            problem = "Hiányzik a Bluetooth-engedély";
            close();
        }
    }

    private void close() {
        running = false;
        h.removeCallbacksAndMessages(null);
        try {
            if (scanner != null) scanner.stopScan(scanCb);
            if (advertiser != null) advertiser.stopAdvertising(advCb);
        } catch (RuntimeException ignored) { }
        for (ClientLink l : new ArrayList<>(outgoing.values())) l.close();
        for (ServerLink l : incoming.values()) mesh.removeLink(l);
        incoming.clear();
        if (server != null) try { server.close(); } catch (RuntimeException ignored) { }
        server = null; scanner = null; advertiser = null;
    }

    private void advertise() {
        if (!running || advertiser == null) return;
        advertiser.startAdvertising(new AdvertiseSettings.Builder()
                        .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_BALANCED)
                        .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH).setConnectable(true).setTimeout(0).build(),
                new AdvertiseData.Builder().addServiceUuid(new ParcelUuid(SERVICE)).build(), advCb);
    }

    private final AdvertiseCallback advCb = new AdvertiseCallback() {
        @Override public void onStartFailure(int e) {
            Log.w(T, "advertise " + e);
            if (e != ADVERTISE_FAILED_ALREADY_STARTED) h.postDelayed(BleNet.this::advertise, 5000);
        }
    };

    /** Az Android fel ora utan visszafogja a keresest, ezert 10 percenkent ujrainditjuk. */
    private void scan() {
        if (!running || scanner == null) return;
        try {
            scanner.stopScan(scanCb);
            scanner.startScan(Collections.singletonList(
                            new ScanFilter.Builder().setServiceUuid(new ParcelUuid(SERVICE)).build()),
                    new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_BALANCED).build(), scanCb);
        } catch (RuntimeException e) { Log.w(T, "scan", e); }
        h.postDelayed(this::scan, 600000);
    }

    private final ScanCallback scanCb = new ScanCallback() {
        @Override public void onScanResult(int type, ScanResult r) { h.post(() -> found(r.getDevice())); }
        @Override public void onScanFailed(int e) { Log.w(T, "scan failed " + e); }
    };

    private void found(BluetoothDevice d) {
        String a = d.getAddress();
        if (!running || outgoing.containsKey(a) || outgoing.size() >= MAX_CLIENTS) return;
        Integer id = known.get(a);
        if (id != null && mesh.linkedTo(id)) return;
        Long t = retryAt.get(a);
        if (t != null && SystemClock.elapsedRealtime() < t) return;
        for (ClientLink l : outgoing.values()) if (!l.ready) return; // egyszerre egy csatlakozas
        ClientLink l = new ClientLink(a);
        outgoing.put(a, l);
        l.gatt = d.connectGatt(ctx, false, l, BluetoothDevice.TRANSPORT_LE, BluetoothDevice.PHY_LE_1M_MASK, h);
        if (l.gatt == null) l.close(); else h.postDelayed(l.timeout, 12000);
    }

    /** Kozos sorbanallas: egyszerre egy csomag van uton, torlodasnal a legregebbi esik ki. */
    private abstract class Base extends BluetoothGattCallback implements Mesh.Link {
        final ArrayDeque<byte[]> q = new ArrayDeque<>();
        boolean inFlight, dead;
        int stamp;

        @Override public void send(byte[] p) {
            h.post(() -> {
                if (dead) return;
                if (q.size() >= MAX_QUEUE) q.poll();
                q.add(p);
                pump();
            });
        }

        void done() { inFlight = false; pump(); }

        void pump() {
            if (inFlight || dead || q.isEmpty()) return;
            boolean ok;
            try { ok = write(q.peek()); } catch (RuntimeException e) { ok = false; }
            inFlight = true;
            int s = ++stamp;
            if (ok) {
                q.poll();
                h.postDelayed(() -> { if (inFlight && s == stamp) done(); }, 1500); // elmaradt visszajelzes
            } else h.postDelayed(() -> { if (inFlight && s == stamp) done(); }, 15);
        }

        abstract boolean write(byte[] p);
    }

    private final class ClientLink extends Base {
        final String addr;
        BluetoothGatt gatt;
        BluetoothGattCharacteristic ch;
        boolean ready, discovering;
        final Runnable timeout = () -> { if (!this.ready) this.close(); };

        ClientLink(String a) { addr = a; }
        @Override public boolean central() { return true; }

        void close() {
            if (dead) return;
            dead = true;
            h.removeCallbacks(timeout);
            int id = mesh.linkId(this);
            if (id != 0) known.put(addr, id);
            mesh.removeLink(this);
            outgoing.remove(addr);
            retryAt.put(addr, SystemClock.elapsedRealtime() + (ready ? 1000 : 4000));
            if (gatt != null) { gatt.disconnect(); gatt.close(); }
        }

        private void discover(BluetoothGatt g) {
            if (discovering || dead) return;
            discovering = true;
            g.discoverServices();
        }

        @Override public void onConnectionStateChange(BluetoothGatt g, int status, int st) {
            if (st != BluetoothProfile.STATE_CONNECTED || status != BluetoothGatt.GATT_SUCCESS) { close(); return; }
            g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH);
            if (!g.requestMtu(517)) discover(g);
            h.postDelayed(() -> discover(g), 2500);
        }
        @Override public void onMtuChanged(BluetoothGatt g, int mtu, int s) { discover(g); }

        @Override public void onServicesDiscovered(BluetoothGatt g, int s) {
            BluetoothGattService sv = g.getService(SERVICE);
            ch = sv == null ? null : sv.getCharacteristic(CHAR);
            BluetoothGattDescriptor d = ch == null ? null : ch.getDescriptor(CCCD);
            if (d == null || !g.setCharacteristicNotification(ch, true)) { close(); return; }
            boolean ok;
            if (Build.VERSION.SDK_INT >= 33)
                ok = g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS;
            else { d.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE); ok = g.writeDescriptor(d); }
            if (!ok) close();
        }

        @Override public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int s) {
            if (dead) return;
            if (s != BluetoothGatt.GATT_SUCCESS) { close(); return; }
            ready = true;
            mesh.addLink(this);
        }

        @Override boolean write(byte[] p) {
            if (Build.VERSION.SDK_INT >= 33)
                return gatt.writeCharacteristic(ch, p, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) == BluetoothStatusCodes.SUCCESS;
            ch.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE);
            ch.setValue(p);
            return gatt.writeCharacteristic(ch);
        }
        @Override public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int s) { done(); }

        // Android 13-tol a masodik valtozat hivodik, regebben az elso.
        @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
            if (Build.VERSION.SDK_INT < 33) got(c.getValue());
        }
        @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] v) { got(v); }

        private void got(byte[] v) {
            if (dead || v == null) return;
            mesh.onPacket(this, v.clone(), SystemClock.elapsedRealtime());
            int id = mesh.linkId(this);
            if (id != 0) known.put(addr, id);
        }
    }

    private final class ServerLink extends Base {
        final BluetoothDevice dev;
        ServerLink(BluetoothDevice d) { dev = d; }
        @Override public boolean central() { return false; }
        @Override boolean write(byte[] p) {
            if (server == null) return false;
            if (Build.VERSION.SDK_INT >= 33)
                return server.notifyCharacteristicChanged(dev, serverChar, false, p) == BluetoothStatusCodes.SUCCESS;
            serverChar.setValue(p);
            return server.notifyCharacteristicChanged(dev, serverChar, false);
        }
    }

    private void dropIncoming(String a) {
        ServerLink l = incoming.remove(a);
        if (l != null) { l.dead = true; mesh.removeLink(l); }
    }

    private final BluetoothGattServerCallback serverCb = new BluetoothGattServerCallback() {
        @Override public void onServiceAdded(int s, BluetoothGattService sv) { h.post(BleNet.this::advertise); }

        @Override public void onConnectionStateChange(BluetoothDevice d, int s, int st) {
            if (st == BluetoothProfile.STATE_DISCONNECTED) h.post(() -> dropIncoming(d.getAddress()));
        }

        @Override public void onDescriptorWriteRequest(BluetoothDevice d, int id, BluetoothGattDescriptor ds,
                                                       boolean prep, boolean resp, int off, byte[] v) {
            h.post(() -> {
                if (server == null) return;
                if (resp) server.sendResponse(d, id, BluetoothGatt.GATT_SUCCESS, off, v);
                dropIncoming(d.getAddress());
                if (v != null && v.length > 0 && v[0] == 1) {
                    ServerLink l = new ServerLink(d);
                    incoming.put(d.getAddress(), l);
                    mesh.addLink(l);
                }
            });
        }

        @Override public void onDescriptorReadRequest(BluetoothDevice d, int id, int off, BluetoothGattDescriptor ds) {
            h.post(() -> {
                if (server != null) server.sendResponse(d, id, BluetoothGatt.GATT_SUCCESS, 0,
                        incoming.containsKey(d.getAddress()) ? new byte[]{1, 0} : new byte[]{0, 0});
            });
        }

        @Override public void onCharacteristicWriteRequest(BluetoothDevice d, int id, BluetoothGattCharacteristic c,
                                                           boolean prep, boolean resp, int off, byte[] v) {
            h.post(() -> {
                if (server == null) return;
                if (resp) server.sendResponse(d, id, BluetoothGatt.GATT_SUCCESS, off, v);
                ServerLink l = incoming.get(d.getAddress());
                if (l == null || v == null) return;
                mesh.onPacket(l, v, SystemClock.elapsedRealtime());
                int peer = mesh.linkId(l);
                if (peer != 0) known.put(d.getAddress(), peer);
            });
        }

        @Override public void onNotificationSent(BluetoothDevice d, int s) {
            h.post(() -> { ServerLink l = incoming.get(d.getAddress()); if (l != null) l.done(); });
        }
    };
}
