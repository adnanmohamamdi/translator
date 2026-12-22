package com.pol.translator;

import java.io.ByteArrayOutputStream;

/**
 * Finds speech in a microphone stream that never stops, so no word is lost. A speech is handed over in
 * parts, cut at natural pauses, while the speaker is still talking. Pure Java; time is counted in frames.
 */
final class Segmenter {

    /** 20 ms of 16 kHz, 16-bit mono. */
    static final int FRAME = 640, MS = 20;
    private static final int SEND = 500, SHORT = 4000, LONG = 9000, LONG_PAUSE = 240, MAX = 22000, PRE = 320, FLOOR = 150;

    interface Listener {
        void onVoice();                              // someone starts, or goes on, talking
        void onPart(int id, byte[] pcm);
        void onDrop(int id);                         // that part went on: it comes again, longer
        void onSpeechOver();
    }

    private final Listener out;
    private final long pauseMs;
    private final double[] levels = new double[FLOOR];
    private final boolean[] recent = new boolean[10];
    private final byte[][] pre = new byte[PRE / MS][];
    private int frames, preCount;
    private ByteArrayOutputStream cur = new ByteArrayOutputStream();
    private boolean active, open;
    private int voicedInPart, sinceVoice, ids;
    private int lastId = -1;
    private byte[] lastPart;
    private float level;

    Segmenter(long pauseMs, Listener out) {
        this.pauseMs = pauseMs;
        this.out = out;
    }

    float level() { return level; }
    boolean talking() { return active; }

    void feed(byte[] f) {
        double sq = 0;
        for (int i = 0; i + 1 < f.length; i += 2) {
            double v = (short) ((f[i] & 0xff) | (f[i + 1] << 8));
            sq += v * v;
        }
        double rms = Math.sqrt(sq / (f.length / 2.0));
        level = (float) Math.min(1, Math.sqrt(rms / 5000));
        levels[frames % FLOOR] = rms;
        frames++;
        double floor = Double.MAX_VALUE;
        for (int i = 0; i < Math.min(frames, FLOOR); i++) floor = Math.min(floor, levels[i]);
        double limit = Math.max(170, Math.min(floor, 2500) * 2.6);
        boolean loud = rms > (active ? limit * 0.7 : limit);
        recent[frames % recent.length] = loud;
        int n = 0;
        for (boolean b : recent) if (b) n++;
        boolean voice = active ? loud : n >= 5;

        if (!active) {
            sinceVoice += MS;
            pre[preCount++ % pre.length] = f.clone();
            if (voice) begin();
            else if (open && sinceVoice >= pauseMs) over();
            return;
        }
        cur.write(f, 0, f.length);
        if (loud) {
            sinceVoice = 0;
            voicedInPart += MS;
        } else {
            sinceVoice += MS;
        }
        int length = cur.size() / FRAME * MS;
        if (sinceVoice >= SEND || length >= LONG && sinceVoice >= LONG_PAUSE) part(cur.toByteArray());
        else if (length >= MAX) cutAtQuietest();
    }

    private void begin() {
        active = true;
        sinceVoice = 0;
        voicedInPart = 100;
        cur = new ByteArrayOutputStream();
        if (open && lastPart != null && lastPart.length / FRAME * MS < SHORT) {
            out.onDrop(lastId);                      // a short breath: translate it as one sentence
            cur.write(lastPart, 0, lastPart.length);
            voicedInPart = 1000;
        }
        lastPart = null;
        for (int i = 0; i < pre.length; i++) {
            byte[] p = pre[(preCount + i) % pre.length];
            if (p != null) cur.write(p, 0, p.length);
        }
        clearPre();
        out.onVoice();
    }

    private void clearPre() {
        java.util.Arrays.fill(pre, null);
        preCount = 0;
    }

    private void part(byte[] pcm) {
        active = false;
        cur = new ByteArrayOutputStream();
        java.util.Arrays.fill(recent, false);
        if (voicedInPart < 240) {                    // a click or a cough
            if (!open) sinceVoice = 0;
            return;
        }
        open = true;
        lastPart = pcm;
        lastId = ++ids;
        out.onPart(lastId, pcm);
    }

    /** No pause for a long time: cut where the voice is weakest, so that no word is split. */
    private void cutAtQuietest() {
        byte[] all = cur.toByteArray();
        int count = all.length / FRAME, best = count - 1;
        double low = Double.MAX_VALUE;
        for (int k = count - 150; k < count - 5; k++) {
            double e = 0;
            for (int i = (k - 2) * FRAME; i < (k + 3) * FRAME; i += 2) e += Math.abs((short) ((all[i] & 0xff) | (all[i + 1] << 8)));
            if (e < low) {
                low = e;
                best = k;
            }
        }
        int at = best * FRAME;
        byte[] first = java.util.Arrays.copyOf(all, at);
        part(first);
        lastPart = null;                             // never merged again
        active = true;
        voicedInPart = 1000;
        cur.write(all, at, all.length - at);
    }

    private void over() {
        open = false;
        lastPart = null;
        out.onSpeechOver();
    }

    /** The speaker tapped "done". */
    void finish() {
        if (active) part(cur.toByteArray());
        active = false;
        if (open) over();
    }

    /** Forgets everything; used after the phone itself has spoken. */
    void reset() {
        active = open = false;
        lastPart = null;
        cur = new ByteArrayOutputStream();
        sinceVoice = 0;
        clearPre();
        java.util.Arrays.fill(recent, false);
    }

    static byte[] wav(byte[] pcm) {
        java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(44 + pcm.length).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        b.put("RIFF".getBytes()).putInt(36 + pcm.length).put("WAVEfmt ".getBytes()).putInt(16).putShort((short) 1)
                .putShort((short) 1).putInt(16000).putInt(32000).putShort((short) 2).putShort((short) 16)
                .put("data".getBytes()).putInt(pcm.length).put(pcm);
        return b.array();
    }
}
