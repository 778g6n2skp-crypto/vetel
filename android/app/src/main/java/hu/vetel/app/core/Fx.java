package hu.vetel.app.core;

/** Radios hangzas: savszures, enyhe torzitas, "vetel" sipszo, recseges. */
public final class Fx {
    private double hpX, hpY, lp;

    /** Helyben alakitja at a mikrofon hangjat. Visszaadja a csucsszintet (0..1). */
    public float radio(short[] p) {
        double peak = 0;
        for (int i = 0; i < p.length; i++) {
            double x = p[i] / 32768.0;
            double h = 0.82 * (hpY + x - hpX);
            hpX = x; hpY = h;
            lp += 0.75 * (h - lp);
            double y = Math.tanh(lp * 3.2) * 0.8;
            peak = Math.max(peak, Math.abs(y));
            p[i] = (short) (y * 32767);
        }
        return (float) peak;
    }

    /** Ket rovid hang az adas vegen, ezt a tobbiek halljak. */
    public static short[][] roger() {
        short[][] f = new short[6][Adpcm.FRAME];
        int n = f.length * Adpcm.FRAME;
        for (int i = 0; i < n; i++) {
            double hz = i < n / 2 ? 1250 : 940;
            double env = Math.min(1, Math.min(i, n - 1 - i) / 60.0);
            f[i / Adpcm.FRAME][i % Adpcm.FRAME] = (short) (Math.sin(2 * Math.PI * hz * i / Adpcm.RATE) * env * 9000);
        }
        return f;
    }

    /** Recsego lecsenges a vevonel. */
    public static short[][] squelch() {
        short[][] f = new short[5][Adpcm.FRAME];
        int n = f.length * Adpcm.FRAME, r = 12345;
        for (int i = 0; i < n; i++) {
            r = r * 1103515245 + 12345;
            double noise = ((r >> 16) & 0x7fff) / 16384.0 - 1;
            f[i / Adpcm.FRAME][i % Adpcm.FRAME] = (short) (noise * 5000 * (1 - (double) i / n));
        }
        return f;
    }
}
