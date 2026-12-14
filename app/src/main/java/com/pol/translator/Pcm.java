package com.pol.translator;

/** 16-bit mono PCM helpers. */
final class Pcm {
    static boolean voiced(byte[] pcm, int from, int len, int threshold) {
        int end = Math.min(pcm.length, from + len);
        for (int i = Math.max(0, from); i + 1 < end; i += 2) {
            int v = (short) ((pcm[i] & 0xff) | (pcm[i + 1] << 8));
            if (Math.abs(v) > threshold) return true;
        }
        return false;
    }

    /** Cuts silence at both ends (keeping a margin) and keeps at most maxBytes from the end. */
    static byte[] trim(byte[] pcm, int frame, int margin, int maxBytes) {
        int a = 0, b = pcm.length / frame * frame;
        while (a < b && !voiced(pcm, a, frame, 600)) a += frame;
        while (b > a && !voiced(pcm, b - frame, frame, 600)) b -= frame;
        if (a >= b) return new byte[0];
        a = Math.max(0, a - margin * frame);
        b = Math.min(pcm.length / frame * frame, b + margin * frame);
        a = Math.max(a, b - maxBytes / frame * frame);
        byte[] out = new byte[b - a];
        System.arraycopy(pcm, a, out, 0, out.length);
        return out;
    }

    static byte[] wav(byte[] pcm, int rate) {
        byte[] w = new byte[44 + pcm.length];
        put(w, 0, "RIFF");
        int32(w, 4, 36 + pcm.length);
        put(w, 8, "WAVEfmt ");
        int32(w, 16, 16);
        w[20] = 1;
        w[22] = 1;
        int32(w, 24, rate);
        int32(w, 28, rate * 2);
        w[32] = 2;
        w[34] = 16;
        put(w, 36, "data");
        int32(w, 40, pcm.length);
        System.arraycopy(pcm, 0, w, 44, pcm.length);
        return w;
    }

    private static void put(byte[] w, int at, String s) {
        for (int i = 0; i < s.length(); i++) w[at + i] = (byte) s.charAt(i);
    }

    private static void int32(byte[] w, int at, int v) {
        for (int i = 0; i < 4; i++) w[at + i] = (byte) (v >> (8 * i));
    }
}
