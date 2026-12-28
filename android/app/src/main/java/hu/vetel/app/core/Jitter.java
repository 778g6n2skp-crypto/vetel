package hu.vetel.app.core;

import java.util.TreeMap;

/** Kisimitja a Bluetooth egyenetlenseget. Egyszerre egy beszelo szol. A pull() 30 ms hangot ad, vagy null-t, ha csend van. */
public final class Jitter {
    static final int PREBUFFER = 10, MAX_WAIT = 50;
    private final TreeMap<Integer, short[]> buf = new TreeMap<>();
    private final short[][] tail;
    private int sender, burst, next, total, waited, tailPos;
    private long started;
    private boolean active, playing;
    private long doneKey;
    private boolean hasDone;
    private short[] last;

    public Jitter(short[][] tail) { this.tail = tail; }

    private static long key(int s, int b) { return ((long) s << 32) | (b & 0xffffffffL); }

    private boolean accept(int s, int b, long now) {
        if (active) return s == sender && b == burst;
        if (hasDone && doneKey == key(s, b)) return false;
        active = true; playing = false;
        sender = s; burst = b; next = 0; total = -1; waited = 0; tailPos = -1; last = null;
        started = now;
        buf.clear();
        return true;
    }

    public synchronized void audio(int s, int b, int seq, short[] pcm, long now) {
        if (seq < 0 || seq > 4000 || !accept(s, b, now) || tailPos >= 0) return;
        if (!playing && buf.isEmpty()) next = seq; // kozben csatlakozott be
        if (!playing) next = Math.min(next, seq);
        if (seq >= next) buf.put(seq, pcm);
    }

    public synchronized void end(int s, int b, int count) {
        if (active && s == sender && b == burst) total = count;
    }

    public synchronized boolean busy() { return active; }
    public synchronized int speaker() { return active ? sender : 0; }

    /** Adas kezdetekor vagy csatornavaltaskor. */
    public synchronized void reset() {
        if (active) finish();
    }

    private void finish() {
        active = false;
        hasDone = true;
        doneKey = key(sender, burst);
        buf.clear();
    }

    public synchronized short[] pull(long now) {
        if (!active) return null;
        if (!playing) {
            if (buf.size() < PREBUFFER && total < 0 && now - started < 600) return null;
            playing = true;
        }
        if (tailPos >= 0) return nextTail();
        short[] f = buf.remove(next);
        if (f != null) {
            next++; waited = 0; last = f;
            return f;
        }
        if (total >= 0 && next >= total) { tailPos = 0; return nextTail(); }
        if (!buf.isEmpty()) { // elveszett keret: halkulo ismetles
            next++;
            return conceal();
        }
        if (++waited > MAX_WAIT) { tailPos = 0; return nextTail(); }
        return conceal();
    }

    private short[] nextTail() {
        if (tailPos >= tail.length) { finish(); return null; }
        short[] f = tail[tailPos++];
        if (tailPos >= tail.length) finish();
        return f;
    }

    private short[] conceal() {
        short[] o = new short[Adpcm.FRAME];
        if (last != null) for (int i = 0; i < o.length; i++) o[i] = (short) (last[i] / 3);
        last = null;
        return o;
    }
}
