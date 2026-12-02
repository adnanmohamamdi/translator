package com.pol.translator;

import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;
import org.vosk.Recognizer;

import java.util.concurrent.LinkedBlockingQueue;

/**
 * Offline live speech-to-text with automatic language detection.
 *
 * Every audio frame of speech is fed to a Persian AND a Korean recognizer at the same time
 * (on its own thread, so the microphone never waits). While someone talks, the live text of the
 * likely language is shown; when a piece ends, the recognizer that is more confident about its
 * words decides the language.
 */
final class VoskEngine implements VoiceSegmenter.FrameSink {

    interface Listener {
        /** Live words while the person is still talking. */
        void onLivePartial(Lang lang, String text);

        /** A finished piece (short pause) with the decided language. */
        void onPiece(int id, Lang lang, String text);
    }

    private static final Object END = new Object();

    private final Listener l;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LinkedBlockingQueue<Object> q = new LinkedBlockingQueue<>();
    private volatile boolean running = true;
    private volatile Lang forced;        // manual button: only this language
    private volatile Lang expected = Lang.FA;

    private Recognizer fa;
    private Recognizer ko;
    private String lastPartial = "";
    private int framesSincePartial;

    VoskEngine(Listener l, Lang forced) {
        this.l = l;
        this.forced = forced;
        Thread t = new Thread(this::loop, "pol-vosk");
        t.setPriority(Thread.MAX_PRIORITY - 1);
        t.start();
    }

    /** Language we expect next (the speakers take turns); used only for the live text. */
    void setExpected(Lang lang) {
        if (lang != null) expected = lang;
    }

    void stop() {
        running = false;
        q.offer(END);
    }

    // ---- FrameSink (called on the audio thread; never blocks)

    @Override
    public void feed(byte[] frame) {
        q.offer(frame);
    }

    @Override
    public void endPiece(int id) {
        q.offer(id);
    }

    @Override
    public void reset() {
        q.offer(Boolean.FALSE);
    }

    // ---- worker thread

    private void loop() {
        try {
            Lang f = forced;
            if ((f == null || f == Lang.FA) && VoskModels.ready(Lang.FA)) {
                fa = new Recognizer(VoskModels.model(Lang.FA), VoiceSegmenter.RATE);
                fa.setWords(true);
            }
            if ((f == null || f == Lang.KO) && VoskModels.ready(Lang.KO)) {
                ko = new Recognizer(VoskModels.model(Lang.KO), VoiceSegmenter.RATE);
                ko.setWords(true);
            }
            while (running) {
                Object o = q.take();
                if (o == END) break;
                if (o instanceof byte[]) {
                    byte[] b = (byte[]) o;
                    if (fa != null) fa.acceptWaveForm(b, b.length);
                    if (ko != null) ko.acceptWaveForm(b, b.length);
                    if (++framesSincePartial >= 6) {       // ~120 ms
                        framesSincePartial = 0;
                        postPartial();
                    }
                } else if (o instanceof Integer) {
                    finishPiece((Integer) o);
                } else if (o == Boolean.FALSE) {
                    if (fa != null) fa.reset();
                    if (ko != null) ko.reset();
                    lastPartial = "";
                }
            }
        } catch (Throwable ignored) {
            // the activity shows "no speech"; diagnostics report Vosk problems
        } finally {
            if (fa != null) fa.close();
            if (ko != null) ko.close();
        }
    }

    private void postPartial() {
        Lang show = forced != null ? forced : expected;
        String a = partialOf(show == Lang.KO ? ko : fa);
        if (a.isEmpty()) {                               // nothing in the expected language: show the other
            Lang other = show.other();
            String b = partialOf(other == Lang.KO ? ko : fa);
            if (!b.isEmpty()) {
                show = other;
                a = b;
            }
        }
        if (a.isEmpty() || a.equals(lastPartial)) return;
        lastPartial = a;
        final Lang fl = show;
        final String ft = a;
        main.post(() -> l.onLivePartial(fl, ft));
    }

    private static String partialOf(Recognizer r) {
        if (r == null) return "";
        try {
            return new JSONObject(r.getPartialResult()).optString("partial", "").trim();
        } catch (Exception e) {
            return "";
        }
    }

    private static final class Res {
        String text = "";
        double score = 0;
        int words = 0;
    }

    private static Res resultOf(Recognizer r) {
        Res res = new Res();
        if (r == null) return res;
        try {
            JSONObject j = new JSONObject(r.getFinalResult());
            res.text = j.optString("text", "").trim();
            JSONArray w = j.optJSONArray("result");
            if (w != null) {
                for (int i = 0; i < w.length(); i++) {
                    double c = w.getJSONObject(i).optDouble("conf", 0.5);
                    res.score += c * c;
                    res.words++;
                }
            } else if (!res.text.isEmpty()) {
                res.words = res.text.split("\\s+").length;
                res.score = res.words * 0.25;
            }
        } catch (Exception ignored) {
        }
        return res;
    }

    private void finishPiece(int id) {
        lastPartial = "";
        Res rf = resultOf(fa);
        Res rk = resultOf(ko);
        Lang lang;
        String text;
        if (forced != null) {
            lang = forced;
            text = forced == Lang.KO ? rk.text : rf.text;
        } else {
            // The more confident recognizer wins; a small bonus for the expected speaker.
            double sf = rf.score + (expected == Lang.FA ? 0.3 : 0);
            double sk = rk.score + (expected == Lang.KO ? 0.3 : 0);
            if (rf.text.isEmpty()) sf = -1;
            if (rk.text.isEmpty()) sk = -1;
            if (sf < 0 && sk < 0) {
                lang = expected;
                text = "";
            } else if (sk > sf) {
                lang = Lang.KO;
                text = rk.text;
            } else {
                lang = Lang.FA;
                text = rf.text;
            }
        }
        final int fid = id;
        final Lang fl = lang;
        final String ft = text;
        main.post(() -> l.onPiece(fid, fl, ft));
    }
}
