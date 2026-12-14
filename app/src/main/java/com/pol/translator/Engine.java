package com.pol.translator;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.speech.RecognitionListener;
import android.speech.RecognitionService;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Turn-taking interpreter: the phone's speech service hears one person, Claude translates,
 * the phone's voice reads the translation, then the other person is heard. Main thread only.
 */
final class Engine implements RecognitionListener {

    static final int AUTO = 0, FROM_FA = 1, FROM_KO = 2;

    static final class Turn {
        final boolean persian;            // who spoke
        String source = "", translation = "", english = "";
        String requestedFor = "", translatedFor = "";
        boolean failed;
        Object view;

        Turn(boolean persian) {
            this.persian = persian;
        }

        boolean ready() {
            return translatedFor.equals(source) || (failed && requestedFor.equals(source));
        }
    }

    interface Listener {
        void onState();
        void onPartial(boolean persian, String text);
        void onTurn(Turn t);
        void onUpdate(Turn t);
        void onLevel(float level);
        void onError(String message);
    }

    private static final Locale FA = new Locale("fa", "IR");

    private final Context ctx;
    private final Prefs prefs;
    private final Claude claude;
    private final Listener ui;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ArrayDeque<String> history = new ArrayDeque<>();
    private final ArrayDeque<Turn> queue = new ArrayDeque<>();      // finished, not yet read aloud
    private final TextToSpeech tts;
    private boolean ttsReady, faVoiceNoted;

    private SpeechRecognizer sr;
    private List<ComponentName> services;
    private int service, clientErrors, silences;
    private long cancelledAt;
    private boolean running, listening, speaking, finishing;
    private int mode;
    private boolean expectPersian = true;
    private Turn turn;                                               // the speaker is still talking

    private final Runnable endTurn = this::endTurn;
    private final Runnable relisten = this::listen;
    private String lastPartial = "";
    /** The service showed words but never delivered a final result: use what was heard. */
    private final Runnable stuck = () -> {
        if (!listening || lastPartial.isEmpty()) return;
        String t = lastPartial;
        cancelRecognizer();
        segment(t, null);
    };

    Engine(Context ctx, Prefs prefs, Claude claude, Listener ui) {
        this.ctx = ctx;
        this.prefs = prefs;
        this.claude = claude;
        this.ui = ui;
        tts = new TextToSpeech(ctx, st -> {
            ttsReady = st == TextToSpeech.SUCCESS;
        });
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override
            public void onStart(String id) { }

            @Override
            public void onDone(String id) {
                main.post(Engine.this::spoken);
            }

            @Override
            public void onError(String id) {
                main.post(Engine.this::spoken);
            }
        });
    }

    boolean running() { return running; }
    int mode() { return mode; }
    boolean listening() { return listening; }
    boolean speaking() { return speaking; }
    boolean translating() { return !queue.isEmpty(); }
    boolean expectPersian() { return expectPersian; }

    // ---------------------------------------------------------------- control

    void start(int m) {
        main.removeCallbacks(relisten);
        cancelRecognizer();
        if (turn != null) closeTurn(turn);
        stopSpeaking();
        mode = m;
        running = true;
        silences = 0;
        if (m == FROM_FA) expectPersian = true;
        else if (m == FROM_KO) expectPersian = false;
        if (queue.isEmpty()) listen();
        ui.onState();
    }

    /** Sentence mode, second tap: the speaker is done. */
    void finishSentence() {
        if (listening) {
            finishing = true;
            try {
                sr.stopListening();               // the last words arrive in onResults
            } catch (Exception e) {
                endTurn();
            }
        } else if (turn != null) {
            endTurn();
        }
        ui.onState();
    }

    void stop() {
        running = false;
        main.removeCallbacks(relisten);
        main.removeCallbacks(endTurn);
        cancelRecognizer();
        if (turn != null) closeTurn(turn);
        ui.onState();
    }

    /** In auto mode: the other person is about to speak. */
    void flipExpected() {
        expectPersian = !expectPersian;
        if (running && listening && turn == null) {
            cancelRecognizer();
            listen();
        }
        ui.onState();
    }

    void stopSpeaking() {
        if (speaking) tts.stop();
        speaking = false;
    }

    /** Reads a text aloud (phrases, replay). False if the phone has no voice for that language. */
    boolean say(String text, boolean korean) {
        if (!voice(korean)) return false;
        cancelRecognizer();
        speaking = true;
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "pol" + SystemClock.elapsedRealtime());
        ui.onState();
        return true;
    }

    boolean voice(boolean korean) {
        if (!ttsReady) return false;
        Locale l = korean ? Locale.KOREA : FA;
        if (tts.isLanguageAvailable(l) < TextToSpeech.LANG_AVAILABLE) return false;
        tts.setLanguage(l);
        return true;
    }

    void release() {
        stop();
        if (sr != null) sr.destroy();
        sr = null;
        tts.shutdown();
    }

    /** One line per part, for the settings check. */
    String report() {
        StringBuilder b = new StringBuilder();
        loadServices();
        b.append("سرویس‌های گفتار گوشی: ");
        if (services.isEmpty()) b.append(SpeechRecognizer.isRecognitionAvailable(ctx) ? "پیش‌فرض" : "✗ هیچ");
        for (int i = 0; i < services.size(); i++) b.append(i == 0 ? "" : "، ").append(services.get(i).getPackageName());
        b.append("\nصدای کره‌ای گوشی: ").append(voice(true) ? "✓" : "✗ نصب نیست");
        b.append("\nصدای فارسی گوشی: ").append(voice(false) ? "✓" : "✗ نصب نیست (ترجمهٔ فارسی فقط نوشته می‌شود)");
        return b.toString();
    }

    // ---------------------------------------------------------------- listening

    private void loadServices() {
        if (services != null) return;
        services = new ArrayList<>();
        List<ResolveInfo> found = ctx.getPackageManager()
                .queryIntentServices(new Intent(RecognitionService.SERVICE_INTERFACE), 0);
        for (ResolveInfo r : found) {
            if (r.serviceInfo == null) continue;
            ComponentName c = new ComponentName(r.serviceInfo.packageName, r.serviceInfo.name);
            String p = c.getPackageName();
            int rank = p.equals("com.google.android.googlequicksearchbox") ? 0 : p.contains("google") ? 1 : 2;
            int at = 0;
            while (at < services.size() && rankOf(services.get(at)) <= rank) at++;
            services.add(at, c);
        }
    }

    private static int rankOf(ComponentName c) {
        String p = c.getPackageName();
        return p.equals("com.google.android.googlequicksearchbox") ? 0 : p.contains("google") ? 1 : 2;
    }

    private boolean ensureRecognizer() {
        if (sr != null) return true;
        loadServices();
        try {
            if (!services.isEmpty()) sr = SpeechRecognizer.createSpeechRecognizer(ctx, services.get(service % services.size()));
            else if (SpeechRecognizer.isRecognitionAvailable(ctx)) sr = SpeechRecognizer.createSpeechRecognizer(ctx);
        } catch (Exception e) {
            sr = null;
        }
        if (sr != null) sr.setRecognitionListener(this);
        return sr != null;
    }

    private void recreate() {
        if (sr != null) {
            try {
                sr.destroy();
            } catch (Exception ignored) {
            }
        }
        sr = null;
        listening = false;
    }

    private boolean nextService() {
        if (services == null || service + 1 >= services.size()) return false;
        service++;
        recreate();
        return true;
    }

    private void listen() {
        main.removeCallbacks(relisten);
        if (!running || speaking || listening || !queue.isEmpty() && turn == null) return;
        if (!ensureRecognizer()) {
            fail("سرویس تشخیص گفتار روی گوشی پیدا نشد. برنامهٔ Google را از Play Store نصب یا به‌روز کنید.");
            return;
        }
        boolean persian = turn != null ? turn.persian : expectPersian;
        String tag = persian ? "fa-IR" : "ko-KR";
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, tag);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, tag);
        i.putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, false);
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
        i.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, ctx.getPackageName());
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L);
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L);
        finishing = false;
        lastPartial = "";
        try {
            sr.startListening(i);
            listening = true;
        } catch (Exception e) {
            recreate();
            main.postDelayed(relisten, 400);
        }
        ui.onState();
    }

    private void cancelRecognizer() {
        main.removeCallbacks(stuck);
        if (sr != null && listening) {
            cancelledAt = SystemClock.elapsedRealtime();
            try {
                sr.cancel();
            } catch (Exception ignored) {
            }
        }
        listening = false;
    }

    private void fail(String message) {
        stop();
        ui.onError(message);
    }

    @Override
    public void onReadyForSpeech(Bundle params) { }

    @Override
    public void onBeginningOfSpeech() {
        main.removeCallbacks(endTurn);          // they are still talking
    }

    @Override
    public void onRmsChanged(float db) {
        ui.onLevel(Math.max(0f, Math.min(1f, (db + 2f) / 12f)));
    }

    @Override
    public void onBufferReceived(byte[] buffer) { }

    @Override
    public void onEndOfSpeech() { }

    @Override
    public void onEvent(int eventType, Bundle params) { }

    private static String best(Bundle b) {
        if (b == null) return "";
        ArrayList<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        return r == null || r.isEmpty() || r.get(0) == null ? "" : r.get(0).trim();
    }

    private boolean languageOf(String text, Bundle b) {
        Boolean p = Script.isPersian(text);
        if (p != null) return p;
        String d = b == null ? null : b.getString("detected_language");
        if (d != null && d.startsWith("ko")) return false;
        if (d != null && d.startsWith("fa")) return true;
        return turn != null ? turn.persian : expectPersian;
    }

    @Override
    public void onPartialResults(Bundle b) {
        String text = best(b);
        if (text.isEmpty() || !running) return;
        main.removeCallbacks(endTurn);
        lastPartial = text;
        main.removeCallbacks(stuck);
        main.postDelayed(stuck, 4000);
        boolean persian = languageOf(text, b);
        String shown = turn != null && turn.persian == persian ? turn.source + " " + text : text;
        ui.onPartial(persian, shown.trim());
    }

    @Override
    public void onResults(Bundle b) {
        listening = false;
        main.removeCallbacks(stuck);
        clientErrors = 0;
        String text = best(b);
        if (text.isEmpty()) text = lastPartial;            // some services put the words only in partial results
        lastPartial = "";
        if (!running && turn == null) return;
        if (text.isEmpty()) {
            silence();
            return;
        }
        segment(text, b);
    }

    /** A piece of speech is finished: add it to the speaker's turn and get its translation ready. */
    private void segment(String text, Bundle b) {
        silences = 0;
        boolean persian = languageOf(text, b);
        if (turn != null && turn.persian != persian) closeTurn(turn);   // the other person answered
        if (turn == null) {
            turn = new Turn(persian);
            turn.source = text;
            ui.onTurn(turn);
        } else {
            turn.source = turn.source + " " + text;
            ui.onUpdate(turn);
        }
        translate(turn);                                                  // ready early if nothing follows
        if (finishing || !running) {
            closeTurn(turn);
            return;
        }
        main.removeCallbacks(endTurn);
        main.postDelayed(endTurn, prefs.pauseMs());
        listen();                                                         // in case they go on talking
    }

    private void silence() {
        if (finishing && turn != null) {
            closeTurn(turn);
            return;
        }
        if (turn != null) {                    // end-of-turn timer is pending; keep listening until it fires
            main.postDelayed(relisten, 50);
            return;
        }
        if (mode != AUTO && ++silences >= 2) {
            stop();
            ui.onError("صدایی شنیده نشد؛ دوباره دکمه را بزنید.");
            return;
        }
        main.postDelayed(relisten, 100);
    }

    @Override
    public void onError(int error) {
        listening = false;
        main.removeCallbacks(stuck);
        if (SystemClock.elapsedRealtime() - cancelledAt < 600 || !running && turn == null) return;
        String heard = lastPartial;
        lastPartial = "";
        if (!heard.isEmpty() && error != SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
            segment(heard, null);                              // words were heard: don't lose them
            return;
        }
        switch (error) {
            case SpeechRecognizer.ERROR_NO_MATCH:
            case SpeechRecognizer.ERROR_SPEECH_TIMEOUT:
                silence();
                return;
            case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS:
                fail("اجازهٔ میکروفون داده نشده است.");
                return;
            case SpeechRecognizer.ERROR_NETWORK:
            case SpeechRecognizer.ERROR_NETWORK_TIMEOUT:
            case SpeechRecognizer.ERROR_SERVER:
                ui.onError("تشخیص گفتار به اینترنت وصل نشد؛ دوباره تلاش می‌شود…");
                main.postDelayed(relisten, 1500);
                return;
            case 12:   // ERROR_LANGUAGE_NOT_SUPPORTED
            case 13:   // ERROR_LANGUAGE_UNAVAILABLE
                if (!nextService()) {
                    fail("زبان " + (expectPersian ? "فارسی" : "کره‌ای") + " روی سرویس گفتار گوشی در دسترس نیست. "
                            + "در برنامهٔ Google › تنظیمات › صدا، این زبان را اضافه کنید.");
                    return;
                }
                main.postDelayed(relisten, 200);
                return;
            case SpeechRecognizer.ERROR_RECOGNIZER_BUSY:
            case SpeechRecognizer.ERROR_CLIENT:
            default:
                if (++clientErrors >= 4) {
                    clientErrors = 0;
                    if (!nextService()) recreate();
                } else {
                    recreate();
                }
                main.postDelayed(relisten, 400);
        }
    }

    // ---------------------------------------------------------------- turns

    private void endTurn() {
        if (turn == null) return;
        cancelRecognizer();
        closeTurn(turn);
    }

    private void closeTurn(Turn t) {
        main.removeCallbacks(endTurn);
        if (t == turn) turn = null;
        expectPersian = mode == AUTO ? !t.persian : expectPersian;
        if (mode != AUTO) running = false;               // sentence mode: one sentence per tap
        translate(t);
        queue.add(t);
        pump();
        ui.onState();
    }

    private void translate(Turn t) {
        final String text = t.source;
        if (text.isEmpty() || text.equals(t.requestedFor)) return;
        t.requestedFor = text;
        String key = prefs.claudeKey();
        if (key.isEmpty()) {
            t.failed = true;
            t.translation = "کلید Claude در تنظیمات وارد نشده است";
            ui.onUpdate(t);
            return;
        }
        claude.translate(key, prefs.accurate(),
                Prompts.system(t.persian, prefs.tone(), prefs.current(), prefs.glossary()),
                Prompts.user(history, text, t.persian), new Claude.Callback() {
                    @Override
                    public void onResult(String translation, String english) {
                        if (!text.equals(t.source)) return;          // they said more meanwhile
                        t.translation = translation;
                        t.english = english;
                        t.translatedFor = text;
                        t.failed = false;
                        ui.onUpdate(t);
                        pump();
                    }

                    @Override
                    public void onError(String message) {
                        if (!text.equals(t.source)) return;
                        t.failed = true;
                        ui.onUpdate(t);
                        ui.onError(message);
                        pump();
                    }
                });
    }

    /** Reads finished turns aloud in order; listens again when all are done. */
    private void pump() {
        if (speaking) return;
        Turn h = queue.peek();
        if (h == null) {
            ui.onState();
            if (running && turn == null) listen();
            return;
        }
        if (!h.ready()) return;                          // its translation is on the way
        queue.poll();
        if (!h.translation.isEmpty() && !h.failed) {
            history.add((h.persian ? "Persian speaker: " : "Korean speaker: ") + h.source + "  →  " + h.translation);
            while (history.size() > 8) history.removeFirst();
        }
        if (prefs.autoSpeak() && !h.failed && !h.translation.isEmpty()) {
            if (say(h.translation, h.persian)) return;  // continues in spoken()
            if (!h.persian && !faVoiceNoted) {
                faVoiceNoted = true;
                ui.onError("صدای فارسی روی این گوشی نصب نیست؛ ترجمهٔ فارسی فقط نوشته می‌شود.");
            }
        }
        pump();
    }

    private void spoken() {
        if (!speaking) return;
        speaking = false;
        ui.onState();
        main.postDelayed(this::pump, 250);               // let the speaker's echo fade
    }
}
