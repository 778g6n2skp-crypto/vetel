import hu.vetel.app.core.*;
/** Ket kliens beszel egymassal egy valodi kozvetiton at. Parameterek: tls|tcp cim [cim2] */
public class NetProbe {
    public static void main(String[] a) throws Exception {
        String[] b = java.util.Arrays.copyOfRange(a, 1, a.length);
        java.util.function.LongSupplier clk = () -> System.nanoTime() / 1000000;
        Proto.Channel ch = new Proto.Channel("446.05", "proba" + System.nanoTime());
        int[] got = new int[2];
        Mesh.Listener no = new Mesh.Listener() { public void onAudio(int s, int u, int q, short[] p) { } public void onEnd(int s, int u, int c) { } public void onPeersChanged() { } };
        Mesh x = Mesh.create(ch, no), y = Mesh.create(ch, new Mesh.Listener() {
            public void onAudio(int s, int u, int q, short[] p) { got[0]++; } public void onEnd(int s, int u, int c) { got[1]++; } public void onPeersChanged() { } });
        NetLink nx = new NetLink(x, ch.topic, b, a[0].equals("tls"), clk), ny = new NetLink(y, ch.topic, b, a[0].equals("tls"), clk);
        x.addLink(nx); y.addLink(ny);
        for (int i = 0; i < 60 && x.peers(clk.getAsLong()).isEmpty(); i++) { Thread.sleep(500); y.sendPresence("Y"); }
        System.out.println("kapcsolat: " + nx.up() + " " + ny.up() + ", latja: " + x.peers(clk.getAsLong()).size());
        int u = x.newBurst(); byte[] f = new Adpcm().encode(new short[240]);
        for (int i = 0; i < 100; i++) { x.sendAudio(u, i, f, clk.getAsLong()); Thread.sleep(30); }
        x.sendEnd(u, 100); Thread.sleep(2500);
        System.out.println("hangkeret: " + got[0] + "/100, lezaras: " + got[1]);
        System.exit(got[0] >= 95 && got[1] == 1 ? 0 : 1);
    }
}
