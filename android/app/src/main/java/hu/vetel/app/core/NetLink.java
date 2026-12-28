package hu.vetel.app.core;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.*;

/** Internetes ut: minimalis MQTT 3.1.1 kliens, ket nyilvanos kozvetiton. Csak titkositott csomag megy at rajta. */
public final class NetLink implements Mesh.Link {
    public static final String[] BROKERS = {"broker.emqx.io:8883", "broker.hivemq.com:8883"};
    private final Mesh mesh;
    private final boolean tls;
    private final java.util.function.LongSupplier clock;
    private final List<Conn> conns = new ArrayList<>();
    private final List<byte[]> queue = new ArrayList<>();
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
    private volatile String topic;
    private volatile boolean running = true;
    private boolean armed;

    public NetLink(Mesh m, String topic, String[] brokers, boolean tls, java.util.function.LongSupplier clock) {
        mesh = m; this.topic = topic; this.tls = tls; this.clock = clock;
        for (String b : brokers) { Conn c = new Conn(b); conns.add(c); c.start(); }
    }

    @Override public boolean central() { return false; }
    @Override public boolean net() { return true; }
    public boolean up() { for (Conn c : conns) if (c.up) return true; return false; }

    @Override public void send(byte[] p) { // 90 ms-onkent egy uzenetbe gyujtve
        if (p.length > 255 || !running) return;
        synchronized (queue) {
            if (!up()) { queue.clear(); return; }
            queue.add(p);
            if (armed) return;
            armed = true;
        }
        try { timer.schedule(this::flush, 90, TimeUnit.MILLISECONDS); } catch (RejectedExecutionException ignored) { }
    }

    private void flush() {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        synchronized (queue) {
            armed = false;
            for (byte[] p : queue) { o.write(p.length); o.write(p, 0, p.length); }
            queue.clear();
        }
        String t = topic;
        for (Conn c : conns) c.write(0x30, str(t), o.toByteArray());
    }

    public void retune(String t) {
        String old = topic;
        topic = t;
        synchronized (queue) { queue.clear(); }
        timer.execute(() -> { for (Conn c : conns) { c.write(0xA2, new byte[]{0, 2}, str(old)); c.subscribe(); } });
    }

    public void close() {
        running = false;
        timer.shutdownNow();
        for (Conn c : conns) { c.interrupt(); new Thread(c::drop).start(); }
    }

    private static byte[] str(String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8), o = new byte[b.length + 2];
        o[0] = (byte) (b.length >> 8); o[1] = (byte) b.length;
        System.arraycopy(b, 0, o, 2, b.length);
        return o;
    }

    private final class Conn extends Thread {
        final String host; final int port;
        volatile boolean up;
        private volatile Socket s;
        private OutputStream out;

        Conn(String hp) {
            super("net");
            setDaemon(true);
            host = hp.substring(0, hp.indexOf(':'));
            port = Integer.parseInt(hp.substring(hp.indexOf(':') + 1));
        }

        void drop() { up = false; Socket x = s; if (x != null) try { x.close(); } catch (IOException ignored) { } }

        void subscribe() { write(0x82, new byte[]{0, 1}, str(topic), new byte[]{0}); }

        synchronized void write(int type, byte[]... parts) {
            if (out == null || (!up && type != 0x10)) return;
            int n = 0;
            for (byte[] p : parts) n += p.length;
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            o.write(type);
            do { int b = n & 127; n >>= 7; o.write(n > 0 ? b | 128 : b); } while (n > 0);
            for (byte[] p : parts) o.write(p, 0, p.length);
            try { out.write(o.toByteArray()); out.flush(); } catch (IOException e) { drop(); }
        }

        @Override public void run() {
            while (running) {
                try { session(); } catch (IOException | RuntimeException ignored) { }
                drop();
                try { Thread.sleep(4000); } catch (InterruptedException e) { return; }
            }
        }

        private void session() throws IOException {
            Socket raw = new Socket();
            s = raw;
            raw.connect(new InetSocketAddress(host, port), 8000);
            raw.setTcpNoDelay(true);
            Socket k = raw;
            if (tls) {
                SSLSocket t = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault()).createSocket(raw, host, port, true);
                SSLParameters p = t.getSSLParameters();
                p.setEndpointIdentificationAlgorithm("HTTPS");
                t.setSSLParameters(p);
                raw.setSoTimeout(8000);
                t.startHandshake();
                k = t;
            }
            s = k;
            k.setSoTimeout(20000);
            DataInputStream in = new DataInputStream(new BufferedInputStream(k.getInputStream()));
            synchronized (this) { out = k.getOutputStream(); }
            write(0x10, new byte[]{0, 4, 'M', 'Q', 'T', 'T', 4, 2, 0, 60}, str("v" + Long.toString(new Random().nextLong() >>> 1, 36)));
            boolean waiting = false;
            while (running) {
                int type;
                try { type = in.readUnsignedByte(); } catch (SocketTimeoutException e) {
                    if (waiting || !up) throw e;
                    waiting = true;
                    write(0xC0);
                    continue;
                }
                waiting = false;
                int n = 0, sh = 0, b;
                do { b = in.readUnsignedByte(); n |= (b & 127) << sh; sh += 7; } while (b > 127 && sh < 28);
                if (n > 100000) throw new IOException("size");
                byte[] d = new byte[n];
                in.readFully(d);
                if (type >> 4 == 2) {
                    if (n < 2 || d[1] != 0) throw new IOException("refused");
                    up = true;
                    subscribe();
                } else if (type >> 4 == 3 && n > 2) {
                    int tl = (d[0] & 255) << 8 | (d[1] & 255), i = 2 + tl;
                    if (i > n || !new String(d, 2, tl, StandardCharsets.UTF_8).equals(topic)) continue;
                    while (i < n) {
                        int l = d[i++] & 255;
                        if (i + l > n) break;
                        mesh.onPacket(NetLink.this, Arrays.copyOfRange(d, i, i + l), clock.getAsLong());
                        i += l;
                    }
                }
            }
        }
    }
}
