package hu.vetel.app;

import android.annotation.SuppressLint;
import android.media.*;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import hu.vetel.app.core.*;

/** Mikrofon es hangszoro. */
final class Voice {
    private static final int F = Adpcm.FRAME;
    private static final int MAX_FRAMES = 2000; // 60 mp egy adas
    final Jitter jitter = new Jitter(Fx.squelch());
    private final Mesh mesh;
    private volatile boolean running = true, talking, recording;
    volatile float level;
    volatile String problem = "";

    Voice(Mesh m) {
        mesh = m;
        new Thread(this::play, "play").start();
    }

    boolean talking() { return talking || recording; }

    boolean press() {
        if (jitter.busy() || talking || recording) return false;
        talking = recording = true;
        new Thread(this::record, "rec").start();
        return true;
    }

    void release() { talking = false; }
    void close() { running = false; talking = false; }

    @SuppressLint("MissingPermission")
    private void record() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        AudioRecord rec = null;
        int burst = mesh.newBurst(), seq = 0;
        try {
            int min = AudioRecord.getMinBufferSize(Adpcm.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            rec = new AudioRecord(MediaRecorder.AudioSource.MIC, Adpcm.RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, Math.max(min, F * 8));
            if (rec.getState() != AudioRecord.STATE_INITIALIZED) throw new IllegalStateException("mic");
            rec.startRecording();
            problem = "";
            Adpcm enc = new Adpcm();
            Fx fx = new Fx();
            short[] b = new short[F];
            while (talking && running && seq < MAX_FRAMES) {
                int n = 0;
                while (n < F) {
                    int r = rec.read(b, n, F - n);
                    if (r <= 0) throw new IllegalStateException("read " + r);
                    n += r;
                }
                level = fx.radio(b);
                mesh.sendAudio(burst, seq++, enc.encode(b), SystemClock.elapsedRealtime());
            }
            for (short[] r : Fx.roger()) mesh.sendAudio(burst, seq++, enc.encode(r), SystemClock.elapsedRealtime());
        } catch (RuntimeException e) {
            Log.w("Vetel", "record", e);
            problem = "Nem érem el a mikrofont";
        } finally {
            mesh.sendEnd(burst, seq);
            if (rec != null) rec.release();
            level = 0;
            talking = recording = false;
        }
    }

    private void play() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        int min = AudioTrack.getMinBufferSize(Adpcm.RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioTrack t = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(Adpcm.RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(Math.max(min, F * 2 * 3)).setTransferMode(AudioTrack.MODE_STREAM).build();
        boolean on = false;
        short[] silence = new short[Math.max(min, F * 2 * 3) / 2];
        while (running) {
            short[] f = jitter.pull(SystemClock.elapsedRealtime());
            if (f != null) {
                if (!on) { t.play(); on = true; }
                t.write(f, 0, f.length);
                float pk = 0;
                for (short s : f) pk = Math.max(pk, Math.abs(s) / 32768f);
                level = pk;
            } else {
                if (on) { // csenddel kitoljuk a puffer veget
                    t.write(silence, 0, silence.length);
                    t.stop();
                    on = false;
                    level = 0;
                }
                SystemClock.sleep(10);
            }
        }
        t.release();
    }
}
