package com.pol.translator;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.Handler;
import android.os.Looper;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Plays translated speech (16-bit mono, 24 kHz), one turn after another. */
final class Player {
    private static final int RATE = 24000;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable idle;
    private volatile int generation;
    private int waiting;                              // main thread only

    Player(Runnable idle) {
        this.idle = idle;
    }

    boolean busy() {
        return waiting > 0;
    }

    void play(byte[] pcm) {
        final byte[] clip = trim(pcm);
        if (clip.length == 0) return;
        waiting++;
        final int gen = generation;
        io.execute(() -> {
            if (gen == generation) write(clip, gen);
            main.post(() -> {
                if (--waiting == 0) idle.run();
            });
        });
    }

    void stop() {
        generation++;
    }

    void release() {
        stop();
        io.shutdown();
    }

    private void write(byte[] clip, int gen) {
        AudioTrack track = null;
        try {
            int min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
            track = new AudioTrack(
                    new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
                    new AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
                    Math.max(min, RATE / 2), AudioTrack.MODE_STREAM, 0);
            track.play();
            int off = 0;
            while (off < clip.length && gen == generation) {
                int n = track.write(clip, off, Math.min(4800, clip.length - off));
                if (n <= 0) break;
                off += n;
            }
            long end = System.currentTimeMillis() + clip.length / 48 + 500;
            while (gen == generation && track.getPlaybackHeadPosition() < off / 2 && System.currentTimeMillis() < end) {
                Thread.sleep(30);
            }
        } catch (Exception ignored) {
            // playback is a convenience; the text is on screen
        } finally {
            if (track != null) track.release();
        }
    }

    static boolean voiced(byte[] pcm, int from) {
        int lo = Math.max(0, from), hi = Math.min(pcm.length, from + 960);
        for (int i = lo; i + 1 < hi; i += 2) {
            int v = (short) ((pcm[i] & 0xff) | (pcm[i + 1] << 8));
            if (Math.abs(v) > 400) return true;
        }
        return false;
    }

    static boolean anyVoice(byte[] pcm) {
        for (int i = 0; i < pcm.length; i += 960) if (voiced(pcm, i)) return true;
        return false;
    }

    /** Removes silence at both ends so speech starts at once. */
    private static byte[] trim(byte[] pcm) {
        int a = 0, b = pcm.length / 960 * 960;
        while (a < b && !voiced(pcm, a)) a += 960;
        while (b > a && !voiced(pcm, b - 960)) b -= 960;
        byte[] out = new byte[b - a];
        System.arraycopy(pcm, a, out, 0, out.length);
        return out;
    }
}
