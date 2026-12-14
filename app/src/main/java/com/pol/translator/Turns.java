package com.pol.translator;

import java.io.ByteArrayOutputStream;

/**
 * Collects what each live session sends and decides when a speaker has finished.
 * Channel FA translates into Persian (hears Korean); channel KO translates into Korean (hears Persian).
 * Pure Java so it can be unit-tested; all calls come from one thread.
 */
final class Turns {
    static final int FA = 0, KO = 1;
    static final long SETTLE_MS = 1000, AUDIO_SETTLE_MS = 800, STUCK_MS = 5000, ORPHAN_MS = 6000;

    static final class Turn {
        final int channel;
        final byte[] audio;          // live (draft) speech
        String source, translation, english = "";
        byte[] spoken;               // speech of the accurate translation
        boolean refining, refined;
        Object view;

        Turn(int channel, String source, String translation, byte[] audio) {
            this.channel = channel;
            this.source = source;
            this.translation = translation;
            this.audio = audio;
        }
    }

    private static final class Buf {
        final StringBuilder src = new StringBuilder(), dst = new StringBuilder();
        final ByteArrayOutputStream audio = new ByteArrayOutputStream();
        long lastSrc, lastDst, lastAudio;

        void clear() {
            src.setLength(0);
            dst.setLength(0);
            audio.reset();
            lastSrc = lastDst = lastAudio = 0;
        }
    }

    private final Buf[] bufs = {new Buf(), new Buf()};

    /** Text of what was said. Both sessions transcribe everything, so keep only the other language. */
    void source(int ch, String text, long now) {
        if (ch == FA ? hasPersian(text) : hasHangul(text)) return;
        bufs[ch].src.append(text);
        bufs[ch].lastSrc = now;
    }

    void translation(int ch, String text, long now) {
        bufs[ch].dst.append(text);
        bufs[ch].lastDst = now;
    }

    /** @param voiced false for silent chunks, which are kept but don't postpone the end of a turn */
    void audio(int ch, byte[] pcm, boolean voiced, long now) {
        bufs[ch].audio.write(pcm, 0, pcm.length);
        if (voiced) bufs[ch].lastAudio = now;
    }

    String liveSource(int ch) {
        return bufs[ch].src.toString().trim();
    }

    String liveTranslation(int ch) {
        return bufs[ch].dst.toString().trim();
    }

    boolean pending() {
        return bufs[FA].dst.length() > 0 || bufs[KO].dst.length() > 0;
    }

    /**
     * @param silentFor how long the microphone has been quiet
     * @param pauseMs   how long a quiet period ends a turn
     * @return a finished turn, or null
     */
    Turn poll(long now, long silentFor, long pauseMs) {
        for (int ch = 0; ch < 2; ch++) {
            Buf b = bufs[ch];
            if (b.dst.toString().trim().isEmpty()) {
                if (silentFor >= ORPHAN_MS && now - b.lastSrc >= ORPHAN_MS) b.clear();
                continue;
            }
            long textIdle = now - Math.max(b.lastDst, b.lastSrc);
            long audioIdle = now - b.lastAudio;
            boolean done = silentFor >= pauseMs && textIdle >= SETTLE_MS && audioIdle >= AUDIO_SETTLE_MS;
            boolean stuck = textIdle >= STUCK_MS && audioIdle >= STUCK_MS;   // noisy room
            if (done || stuck) {
                Turn t = new Turn(ch, liveSource(ch), liveTranslation(ch), b.audio.toByteArray());
                b.clear();
                if (bufs[1 - ch].dst.length() == 0) bufs[1 - ch].clear();
                return t;
            }
        }
        return null;
    }

    void clear() {
        bufs[FA].clear();
        bufs[KO].clear();
    }

    static boolean hasHangul(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= 0xAC00 && c <= 0xD7A3) || (c >= 0x1100 && c <= 0x11FF) || (c >= 0x3130 && c <= 0x318F)) return true;
        }
        return false;
    }

    static boolean hasPersian(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x0620 && c <= 0x06D3) return true;
        }
        return false;
    }
}
