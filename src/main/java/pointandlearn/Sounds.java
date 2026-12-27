package pointandlearn;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.SourceDataLine;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

// short beeps so you can hear if the camera sees your hand w/o looking
// beeps not words, so they dont block voice commands like talking does
public final class Sounds {

    private static final float RATE = 44100f;
    private static final ExecutorService PLAYER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "sounds");
        t.setDaemon(true);
        return t;
    });
    private static volatile boolean broken;

    private Sounds() {
    }

    // going up = found
    public static void handFound() {
        play(70, 660, 990);
    }

    // going down = lost
    public static void handLost() {
        play(90, 440, 300);
    }

    // 3 quick ones going up = got the circle
    public static void gotIt() {
        play(60, 660, 880, 1320);
    }

    private static void play(int msEach, int... freqs) {
        if (broken) {
            return;
        }
        PLAYER.submit(() -> {
            try {
                byte[] pcm = tones(msEach, freqs);
                AudioFormat format = new AudioFormat(RATE, 16, 1, true, false);
                SourceDataLine line = AudioSystem.getSourceDataLine(format);
                line.open(format);
                line.start();
                line.write(pcm, 0, pcm.length);
                line.drain();
                line.close();
            } catch (Exception e) {
                broken = true; // no sound card etc, dont keep trying
                AppLog.warn("cant play beeps: " + e.getMessage());
            }
        });
    }

    // sine tones back to back, quick fade in/out so they dont click
    static byte[] tones(int msEach, int... freqs) {
        int perTone = (int) (RATE * msEach / 1000);
        int fade = Math.min(perTone / 4, (int) (RATE * 0.008));
        byte[] out = new byte[perTone * freqs.length * 2];
        int i = 0;
        for (int f : freqs) {
            for (int n = 0; n < perTone; n++) {
                double env = Math.min(1.0, Math.min(n, perTone - 1 - n) / (double) Math.max(1, fade));
                short s = (short) (Math.sin(2 * Math.PI * f * n / RATE) * env * 0.35 * Short.MAX_VALUE);
                out[i++] = (byte) s;
                out[i++] = (byte) (s >> 8);
            }
        }
        return out;
    }
}
