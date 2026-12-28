package hu.vetel.app.core;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/** Csomagok kiszurese, megfejtese es tovabbadasa a szomszedoknak. */
public final class Mesh {
    public interface Link {
        void send(byte[] packet);
        /** true, ha ezt a kapcsolatot mi kezdemenyeztuk. */
        boolean central();
        /** true, ha internetes ut, sok tarssal egyszerre. */
        default boolean net() { return false; }
    }

    public interface Listener {
        void onAudio(int sender, int burst, int seq, short[] pcm);
        void onEnd(int sender, int burst, int count);
        void onPeersChanged();
    }

    public static final class Peer {
        public String name;
        public int hops;
        public boolean net;
        public long seen;
    }

    static final long PEER_TIMEOUT = 16000;
    public final int myId;
    private final Listener listener;
    private final Map<Link, Integer> links = new LinkedHashMap<>();
    private final Map<Integer, Peer> peers = new HashMap<>();
    private final Map<String, Boolean> seen = new LinkedHashMap<String, Boolean>() {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Boolean> e) { return size() > 4000; }
    };
    private Proto.Channel channel;
    private int burst;
    private final Map<Integer, Long> viaNet = new HashMap<>();

    /** Amit senki nem hallott, megorizzuk, es leadjuk, ha lesz valaki hallotavon. */
    private static final class Kept { final int burst; final long at; final List<byte[]> packets = new ArrayList<>(); boolean ended; int pos;
        Kept(int b, long t) { burst = b; at = t; } }
    private final ArrayDeque<Kept> outbox = new ArrayDeque<>();
    private long nextAt;

    public Mesh(int id, int firstBurst, Proto.Channel ch, Listener l) {
        myId = id; burst = firstBurst; channel = ch; listener = l;
    }

    public static Mesh create(Proto.Channel ch, Listener l) {
        Random r = new java.security.SecureRandom();
        int id;
        do id = r.nextInt(); while (id == 0);
        return new Mesh(id, r.nextInt(), ch, l);
    }

    public synchronized void setChannel(Proto.Channel ch) {
        channel = ch;
        peers.clear();
        viaNet.clear();
        outbox.clear();
    }

    public void addLink(Link l) {
        synchronized (this) { links.put(l, 0); }
        if (l.central()) l.send(Proto.hello(myId));
    }

    public synchronized void removeLink(Link l) { links.remove(l); }
    public synchronized boolean linkedTo(int id) { return links.containsValue(id); }
    public synchronized int linkId(Link l) { Integer i = links.get(l); return i == null ? 0 : i; }

    public synchronized List<Peer> peers(long now) {
        List<Peer> out = new ArrayList<>();
        for (Peer p : peers.values()) if (now - p.seen < PEER_TIMEOUT) out.add(p);
        Collections.sort(out, (a, b) -> a.name.compareToIgnoreCase(b.name));
        return out;
    }

    public synchronized String nameOf(int id) {
        Peer p = peers.get(id);
        return p == null ? "" : p.name;
    }

    public synchronized int newBurst() { return ++burst; }

    public void sendAudio(int b, int seq, byte[] adpcm, long now) {
        synchronized (this) {
            if (seq == 0 && peers(now).isEmpty()) {
                if (outbox.size() >= 5) outbox.poll();
                outbox.add(new Kept(b, now));
            }
        }
        originate(Proto.AUDIO, b, seq, adpcm);
    }
    public void sendEnd(int b, int count) { originate(Proto.END, b, count, new byte[0]); }

    public synchronized int kept() { return outbox.size(); }

    /** Surun hivando, ha epp senki nem beszel. Valos idoben adja le a megorzott uzeneteket. */
    public void pump(long now) {
        byte[] p;
        synchronized (this) {
            while (!outbox.isEmpty() && outbox.peek().ended && now - outbox.peek().at > 7200000) outbox.poll();
            Kept k = outbox.peek();
            if (k == null || !k.ended || peers(now).isEmpty()) return;
            if (now - nextAt > 500) nextAt = now + 700; // var kicsit, hogy a kapcsolat beerjen
            if (now < nextAt) return;
            p = k.packets.get(k.pos++);
            nextAt += 28;
            if (k.pos >= k.packets.size()) { outbox.poll(); nextAt += 1500; }
        }
        for (Link l : targets(null)) l.send(p);
    }

    public void sendPresence(String name) {
        byte[] n = name.getBytes(StandardCharsets.UTF_8);
        while (n.length > 40) {
            name = name.substring(0, name.offsetByCodePoints(name.length(), -1));
            n = name.getBytes(StandardCharsets.UTF_8);
        }
        originate(Proto.PRESENCE, newBurst(), 0, n);
    }

    private void originate(int type, int b, int seq, byte[] body) {
        Proto.Channel ch;
        synchronized (this) { ch = channel; }
        byte[] p = Proto.seal(ch, type, myId, b, seq, body);
        if (type != Proto.PRESENCE) synchronized (this) {
            Kept k = outbox.peekLast();
            if (k != null && k.burst == b && !k.ended) { k.packets.add(p); k.ended = type == Proto.END; }
        }
        for (Link l : targets(null)) l.send(p);
    }

    /** Szomszedonkent egy kapcsolat; ha ketto van, mindket oldal ugyanazt valasztja. */
    private synchronized Collection<Link> targets(Link except) {
        Map<Integer, Link> best = new HashMap<>();
        List<Link> out = new ArrayList<>();
        int skip = except == null ? 0 : linkId(except);
        for (Map.Entry<Link, Integer> e : links.entrySet()) {
            int id = e.getValue();
            Link l = e.getKey();
            if (l == except || (id != 0 && id == skip)) continue;
            if (id == 0) { out.add(l); continue; }
            Link b = best.get(id);
            if (b == null || l.central() == (myId < id)) best.put(id, l);
        }
        out.addAll(best.values());
        return out;
    }

    public void onPacket(Link from, byte[] raw, long now) {
        Proto.Packet p = Proto.parse(raw);
        if (p == null || p.sender == myId) return;
        if (p.type == Proto.HELLO) {
            synchronized (this) {
                if (!links.containsKey(from)) return;
                links.put(from, p.sender);
            }
            if (!from.central()) from.send(Proto.hello(myId));
            return;
        }
        Proto.Channel ch;
        synchronized (this) {
            if (from.net()) viaNet.put(p.sender, now);
            String k = p.sender + ":" + p.burst + ":" + p.seq + ":" + p.type;
            if (seen.put(k, true) != null) return;
            ch = channel;
        }
        byte[] body = null;
        if (p.tag == ch.tag) {
            body = Proto.open(ch, raw);
            if (body == null) return; // hamis vagy serult, nem adjuk tovabb
        }
        if (p.ttl > 1) {
            byte[] fwd = raw.clone();
            fwd[2] = (byte) (p.ttl - 1);
            boolean online;
            synchronized (this) { Long t = viaNet.get(p.sender); online = from.net() || (t != null && now - t < 15000); }
            for (Link l : targets(from)) if (!l.net() || !online) l.send(fwd);
        }
        if (body == null) return;
        if (p.type == Proto.AUDIO) {
            short[] pcm = Adpcm.decode(body);
            if (pcm != null) listener.onAudio(p.sender, p.burst, p.seq, pcm);
        } else if (p.type == Proto.END) {
            listener.onEnd(p.sender, p.burst, p.seq);
        } else {
            synchronized (this) {
                if (ch != channel) return;
                Peer q = new Peer();
                q.name = new String(body, StandardCharsets.UTF_8);
                q.hops = Proto.MAX_TTL - p.ttl;
                q.seen = now;
                q.net = from.net();
                peers.put(p.sender, q);
            }
            listener.onPeersChanged();
        }
    }
}
