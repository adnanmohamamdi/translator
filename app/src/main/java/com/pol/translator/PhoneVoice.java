package com.pol.translator;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Reads aloud with any speech engine installed on the phone, not only the default one. */
final class PhoneVoice implements Conversation.Voice {

    private static final Locale FA = new Locale("fa", "IR");

    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<TextToSpeech> engines = new ArrayList<>();      // ready ones, the default first
    private final List<TextToSpeech> all = new ArrayList<>();
    private TextToSpeech speaking;
    private String current = "";
    private Runnable done;
    private int count;
    private boolean closed;
    private final Runnable overdue = () -> finished(current);

    PhoneVoice(Context ctx) {
        this.ctx = ctx;
        add(null);
    }

    private void add(String engine) {
        final TextToSpeech[] t = new TextToSpeech[1];
        t[0] = new TextToSpeech(ctx, st -> main.post(() -> {
            if (closed) return;
            if (st == TextToSpeech.SUCCESS) {
                t[0].setOnUtteranceProgressListener(new Progress());
                if (engine == null) engines.add(0, t[0]);
                else engines.add(t[0]);
            }
            if (engine == null) {
                String main = t[0].getDefaultEngine();
                for (TextToSpeech.EngineInfo e : t[0].getEngines()) if (!e.name.equals(main)) add(e.name);
            }
        }), engine);
        all.add(t[0]);
    }

    private TextToSpeech pick(boolean korean) {
        for (TextToSpeech t : engines) {
            try {
                if (t.isLanguageAvailable(korean ? Locale.KOREA : FA) >= TextToSpeech.LANG_AVAILABLE) return t;
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    boolean has(boolean korean) {
        return pick(korean) != null;
    }

    @Override
    public boolean say(String text, boolean korean, Runnable whenDone) {
        stop();
        TextToSpeech t = pick(korean);
        if (t == null || t.setLanguage(korean ? Locale.KOREA : FA) < TextToSpeech.LANG_AVAILABLE) return false;
        String id = "pol" + ++count;
        if (t.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) != TextToSpeech.SUCCESS) return false;
        speaking = t;
        current = id;
        done = whenDone;
        main.postDelayed(overdue, 6000 + 300L * text.length());       // an engine that never reports back
        return true;
    }

    @Override
    public void stop() {
        main.removeCallbacks(overdue);
        done = null;
        current = "";
        if (speaking != null) speaking.stop();
        speaking = null;
    }

    private void finished(String id) {
        if (done == null || !id.equals(current)) return;
        Runnable d = done;
        main.removeCallbacks(overdue);
        done = null;
        speaking = null;
        d.run();
    }

    void close() {
        closed = true;
        stop();
        for (TextToSpeech t : all) t.shutdown();
    }

    private final class Progress extends UtteranceProgressListener {
        @Override
        public void onStart(String id) { }

        @Override
        public void onDone(String id) {
            main.post(() -> finished(id));
        }

        @Override
        public void onError(String id) {
            main.post(() -> finished(id));
        }
    }
}
