package hu.vetel.app.core;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Csomagformatum. Az ios/Sources/Core.swift ugyanezt valositja meg: egyutt modositsd oket. */
public final class Proto {
    public static final int VERSION = 1, HEADER = 20, TAG = 16, MAX_TTL = 6;
    public static final int AUDIO = 1, END = 2, PRESENCE = 3, HELLO = 4;

    private Proto() {}

    /** A frekvencia es a csoportkod egyutt adja a kulcsot. */
    public static final class Channel {
        public final byte[] key;
        public final int tag;
        public final String topic;

        public Channel(String freq, String code) {
            String c = java.text.Normalizer.normalize(code, java.text.Normalizer.Form.NFC);
            key = sha(("VETEL1|" + freq + "|" + c).getBytes(StandardCharsets.UTF_8));
            byte[] t = new byte[4 + key.length];
            System.arraycopy("tag|".getBytes(StandardCharsets.UTF_8), 0, t, 0, 4);
            System.arraycopy(key, 0, t, 4, key.length);
            byte[] h = sha(t);
            tag = ByteBuffer.wrap(h).getInt();
            StringBuilder s = new StringBuilder("vetel1/");
            for (int i = 4; i < 20; i++) s.append(Character.forDigit(h[i] >> 4 & 15, 16)).append(Character.forDigit(h[i] & 15, 16));
            topic = s.toString();
        }
    }

    public static final class Packet {
        public int type, ttl, tag, sender, burst, seq;
    }

    static byte[] sha(byte[] b) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(b);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    static byte[] header(int type, int ttl, int tag, int sender, int burst, int seq) {
        return ByteBuffer.allocate(HEADER).put((byte) VERSION).put((byte) type).put((byte) ttl).put((byte) 0)
                .putInt(tag).putInt(sender).putInt(burst).putInt(seq).array();
    }

    public static byte[] hello(int sender) {
        return header(HELLO, 0, 0, sender, 0, 0);
    }

    public static Packet parse(byte[] p) {
        if (p == null || p.length < HEADER || p[0] != VERSION) return null;
        ByteBuffer b = ByteBuffer.wrap(p);
        Packet k = new Packet();
        k.type = p[1];
        k.ttl = p[2];
        k.tag = b.getInt(4);
        k.sender = b.getInt(8);
        k.burst = b.getInt(12);
        k.seq = b.getInt(16);
        if (k.type < AUDIO || k.type > HELLO || k.ttl < 0 || k.ttl > MAX_TTL) return null;
        if (k.type != HELLO && p.length < HEADER + TAG) return null;
        return k;
    }

    public static byte[] seal(Channel ch, int type, int sender, int burst, int seq, byte[] body) {
        byte[] h = header(type, MAX_TTL, ch.tag, sender, burst, seq);
        byte[] c = crypt(Cipher.ENCRYPT_MODE, ch, h, body, 0, body.length);
        byte[] out = Arrays.copyOf(h, HEADER + c.length);
        System.arraycopy(c, 0, out, HEADER, c.length);
        return out;
    }

    /** null, ha a csomag serult vagy mas csatornae. */
    public static byte[] open(Channel ch, byte[] p) {
        return crypt(Cipher.DECRYPT_MODE, ch, p, p, HEADER, p.length - HEADER);
    }

    private static byte[] crypt(int mode, Channel ch, byte[] head, byte[] in, int off, int len) {
        try {
            byte[] aad = Arrays.copyOf(head, HEADER);
            aad[2] = 0; // a ttl utkozben valtozik
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(mode, new SecretKeySpec(ch.key, "AES"), new GCMParameterSpec(128, Arrays.copyOfRange(head, 8, 20)));
            c.updateAAD(aad);
            return c.doFinal(in, off, len);
        } catch (GeneralSecurityException e) {
            if (mode == Cipher.ENCRYPT_MODE) throw new IllegalStateException(e);
            return null;
        }
    }
}
