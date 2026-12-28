import hu.vetel.app.core.*;
import java.util.*;

public class CoreTest {
    static void ok(boolean c, String m) { if (!c) throw new AssertionError(m); System.out.println("ok  " + m); }
    static String hex(byte[] b) { StringBuilder s = new StringBuilder(); for (byte x : b) s.append(String.format("%02x", x)); return s.toString(); }

    static class Node implements Mesh.Listener {
        Mesh m; int audio, ends; Jitter j = new Jitter(Fx.squelch());
        Node(int id, Proto.Channel c) { m = new Mesh(id, id * 100, c, this); }
        public void onAudio(int s, int b, int q, short[] p) { audio++; j.audio(s, b, q, p, 0); }
        public void onEnd(int s, int b, int n) { ends++; j.end(s, b, n); }
        public void onPeersChanged() {}
    }
    static ArrayDeque<Runnable> net = new ArrayDeque<>();
    static int sent;
    static class L implements Mesh.Link {
        Node to; L other; boolean c;
        public void send(byte[] p) { sent++; net.add(() -> to.m.onPacket(other, p, 0)); }
        public boolean central() { return c; }
    }
    static void link(Node a, Node b) {
        L x = new L(), y = new L();
        x.to = b; x.other = y; x.c = true; y.to = a; y.other = x;
        b.m.addLink(y); a.m.addLink(x); run();
    }
    static void run() { while (!net.isEmpty()) net.poll().run(); }

    public static void main(String[] a) throws Exception {
        short[] sine = new short[Adpcm.FRAME];
        for (int i = 0; i < sine.length; i++) sine[i] = (short) (((i * 37) % 200 - 100) * 90);
        Proto.Channel ch = new Proto.Channel("446.05", "túra");
        byte[] enc = new Adpcm().encode(sine);
        byte[] pkt = Proto.seal(ch, Proto.AUDIO, 0x01020304, 0x0a0b0c0d, 7, enc);
        int h = 0; for (short s : Adpcm.decode(enc)) h = h * 31 + s;
        if (a.length > 0) { // tesztvektor a Swift-valtozathoz
            System.out.println(hex(ch.key) + "\n" + ch.tag + "\n" + hex(enc) + "\n" + h + "\n" + hex(pkt)); return;
        }
        ok(pkt.length <= 182, "a hangcsomag belefer egy iPhone BLE csomagba: " + pkt.length + " bajt");
        ok(Arrays.equals(Proto.open(ch, pkt), enc), "titkositas oda-vissza");
        ok(Proto.open(new Proto.Channel("446.06", "túra"), pkt) == null, "mas frekvencia nem hallja");
        ok(Proto.open(new Proto.Channel("446.05", ""), pkt) == null, "mas csoportkod nem hallja");
        double e = 0, p = 0; Adpcm ad = new Adpcm();
        for (int f = 0; f < 30; f++) { short[] s = new short[240];
            for (int i = 0; i < 240; i++) s[i] = (short) (9000 * Math.sin((f * 240 + i) * 2 * Math.PI * 500 / 8000));
            short[] d = Adpcm.decode(ad.encode(s));
            if (f > 2) for (int i = 0; i < 240; i++) { p += s[i] * (double) s[i]; e += Math.pow(s[i] - d[i], 2); } }
        double snr = 10 * Math.log10(p / e); ok(snr > 18, "hangminoseg, jel/zaj " + Math.round(snr) + " dB");

        Node[] n = new Node[6];
        for (int i = 0; i < 6; i++) n[i] = new Node(i + 1, i == 2 ? new Proto.Channel("446.99", "") : ch);
        for (int i = 0; i < 5; i++) link(n[i], n[i + 1]);
        link(n[1], n[0]); // kettos kapcsolat
        n[0].m.sendPresence("Olivér");
        run();
        ok(n[5].m.peers(0).size() == 1 && n[5].m.peers(0).get(0).hops == 4, "6 telefonos lanc vegen latszik, 4 kozvetitovel");
        int b = n[0].m.newBurst(); sent = 0;
        for (int i = 0; i < 50; i++) n[0].m.sendAudio(b, i, enc, 0);
        n[0].m.sendEnd(b, 50); run();
        ok(n[5].audio == 50 && n[5].ends == 1, "a lanc vegere minden hangkeret atjut, egyszer");
        ok(n[2].audio == 0, "a mas csatornan levo koztes telefon tovabbad, de nem hallja");
        ok(sent == 51 * 5, "kettos kapcsolaton sincs felesleges forgalom");
        link(n[5], n[0]); int b2 = n[0].m.newBurst(); n[0].m.sendAudio(b2, 0, enc, 0); run();
        ok(n[5].audio == 51 && n[1].audio == 51, "korben sem ismetlodik");
        int k = 0; for (int t = 0; t < 200; t++) if (n[5].j.pull(1000) != null) k++;
        ok(k == 55 && !n[5].j.busy(), "lejatszas: 50 keret + recseges, utana csend");

        Jitter j = new Jitter(Fx.squelch());
        for (int i : new int[]{1, 0, 3, 2, 5, 7, 6}) j.audio(9, 9, i, sine, 0); // 4 elveszett
        j.end(9, 9, 8); k = 0; while (j.pull(0) != null) k++;
        ok(k == 13, "osszekevert es elveszett keret kezelese");
        j.audio(9, 9, 2, sine, 0); ok(!j.busy(), "elkesett csomag nem inditja ujra");
        j.audio(9, 10, 0, sine, 0); k = 0; for (int t = 0; t < 300; t++) if (j.pull(700) != null) k++;
        ok(!j.busy(), "megszakadt adas magatol lezarul");
        ok(new Proto.Packet() != null && Proto.parse(new byte[5]) == null, "szemet csomag eldobva");
        Node p1 = new Node(71, ch), p2 = new Node(72, ch);
        int kb = p1.m.newBurst(); for (int i = 0; i < 20; i++) p1.m.sendAudio(kb, i, enc, 0); p1.m.sendEnd(kb, 20);
        p1.m.pump(100); ok(p1.m.kept() == 1, "senki nincs a kozelben: az uzenet megmarad");
        link(p1, p2); p2.m.sendPresence("Bence"); run();
        for (long t = 1000; t < 4000; t += 10) { p1.m.pump(t); run(); }
        ok(p2.audio == 20 && p2.ends == 1 && p1.m.kept() == 0, "amint valaki a kozelbe er, megkapja");
        System.out.println("MIND JO");
    }
}
