package hu.vetel.app.core;

/** IMA ADPCM, 8 kHz mono, 30 ms-os keretek. Minden keret onalloan dekodolhato, igy egy elveszett csomag nem rontja el a tobbit. */
public final class Adpcm {
    public static final int RATE = 8000, FRAME = 240, BYTES = 3 + FRAME / 2;
    private static final int[] IDX = {-1, -1, -1, -1, 2, 4, 6, 8};
    private static final int[] STEP = {7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45, 50, 55,
            60, 66, 73, 80, 88, 97, 107, 118, 130, 143, 157, 173, 190, 209, 230, 253, 279, 307, 337, 371, 408, 449, 494,
            544, 598, 658, 724, 796, 876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066, 2272, 2499, 2749, 3024,
            3327, 3660, 4026, 4428, 4871, 5358, 5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899, 15289,
            16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767};

    private int pred, index;

    private void step(int code) {
        int s = STEP[index], d = s >> 3;
        if ((code & 4) != 0) d += s;
        if ((code & 2) != 0) d += s >> 1;
        if ((code & 1) != 0) d += s >> 2;
        pred = Math.max(-32768, Math.min(32767, (code & 8) != 0 ? pred - d : pred + d));
        index = Math.max(0, Math.min(88, index + IDX[code & 7]));
    }

    public byte[] encode(short[] pcm) {
        byte[] o = new byte[BYTES];
        o[0] = (byte) (pred >> 8);
        o[1] = (byte) pred;
        o[2] = (byte) index;
        for (int i = 0; i < FRAME; i++) {
            int s = STEP[index], d = pcm[i] - pred, c = 0;
            if (d < 0) { c = 8; d = -d; }
            if (d >= s) { c |= 4; d -= s; }
            if (d >= s >> 1) { c |= 2; d -= s >> 1; }
            if (d >= s >> 2) c |= 1;
            step(c);
            o[3 + i / 2] |= (byte) ((i & 1) == 0 ? c << 4 : c);
        }
        return o;
    }

    public static short[] decode(byte[] b) {
        if (b.length != BYTES || b[2] < 0 || b[2] > 88) return null;
        Adpcm a = new Adpcm();
        a.pred = (b[0] << 8) | (b[1] & 255);
        a.index = b[2];
        short[] o = new short[FRAME];
        for (int i = 0; i < FRAME; i++) {
            int v = b[3 + i / 2] & 255;
            a.step((i & 1) == 0 ? v >> 4 : v & 15);
            o[i] = (short) a.pred;
        }
        return o;
    }
}
