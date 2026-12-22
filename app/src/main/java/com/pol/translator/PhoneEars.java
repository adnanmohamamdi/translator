package com.pol.translator;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognitionListener;
import android.speech.RecognitionService;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;

import java.util.ArrayList;
import java.util.List;

/**
 * The phone's speech recognition. Hides its quirks: late callbacks of old sessions, results that
 * only arrive as partials, sessions that never end, busy services, services without a language.
 */
final class PhoneEars implements Conversation.Ears {

    interface Level {
        void onLevel(float level);
    }

    interface Hints {
        ArrayList<String> hints(boolean persian);
    }

    /** Tests set this to use their own service. */
    static ComponentName only;

    private static final int NO_SPEECH_MS = 15000, NO_WORDS_MS = 10000, NO_FINAL_MS = 5000, FINISH_MS = 2000;

    private final Context ctx;
    private final Hints hints;
    private final Level level;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Conversation target;

    private List<ComponentName> services;
    private final int[] service = {0, 0};          // chosen service per language: [Korean, Persian]
    private SpeechRecognizer recognizer;
    private ComponentName recognizerService;
    private int uses;                              // long conversations: a fresh recognizer now and then
    private Session session;
    private int failures;                          // in a row, without any result
    private boolean plain;                         // the service rejects optional settings

    PhoneEars(Context ctx, Hints hints, Level level) {
        this.ctx = ctx;
        this.hints = hints;
        this.level = level;
    }

    void connect(Conversation c) {
        target = c;
    }

    @Override
    public void listen(boolean persian) {
        if (session != null) cancel();
        open(persian);
    }

    @Override
    public void finish() {
        Session s = session;
        if (s == null) return;
        try {
            recognizer.stopListening();            // the last words arrive in onResults
        } catch (Exception ignored) {
        }
        s.expect(FINISH_MS);
    }

    @Override
    public void cancel() {
        main.removeCallbacksAndMessages(null);
        if (session != null) session.over = true;
        session = null;
        // A destroyed recognizer can't deliver late callbacks to the next session.
        if (recognizer != null) {
            try {
                recognizer.cancel();
                recognizer.destroy();
            } catch (Exception ignored) {
            }
        }
        recognizer = null;
    }

    /** Names of the speech services, for the check in settings. */
    String describe() {
        load();
        if (services.isEmpty()) return SpeechRecognizer.isRecognitionAvailable(ctx) ? "✓ پیش‌فرض گوشی" : "✗ پیدا نشد؛ برنامهٔ Google را نصب کنید";
        StringBuilder b = new StringBuilder("✓ ");
        for (int i = 0; i < services.size(); i++) b.append(i == 0 ? "" : "، ").append(services.get(i).getPackageName());
        return b.toString();
    }

    private static int rank(ComponentName c) {
        String p = c.getPackageName();
        return p.equals("com.google.android.googlequicksearchbox") ? 0 : p.startsWith("com.google.") ? 1 : 2;
    }

    private void load() {
        if (services != null) return;
        services = new ArrayList<>();
        if (only != null) {
            services.add(only);
            return;
        }
        for (ResolveInfo r : ctx.getPackageManager()
                .queryIntentServices(new Intent(RecognitionService.SERVICE_INTERFACE), 0)) {
            if (r.serviceInfo == null) continue;
            ComponentName c = new ComponentName(r.serviceInfo.packageName, r.serviceInfo.name);
            int at = 0;
            while (at < services.size() && rank(services.get(at)) <= rank(c)) at++;
            services.add(at, c);
        }
    }

    private void open(boolean persian) {
        load();
        ComponentName wanted = services.isEmpty() ? null : services.get(service[persian ? 1 : 0]);
        if (recognizer != null && (wanted != recognizerService || ++uses > 25)) cancel();
        if (recognizer == null) uses = 0;
        recognizerService = wanted;
        try {
            if (recognizer != null) {
                // Kept from a session that ended by itself: starts faster, so fewer words are missed.
            } else if (wanted != null) {
                recognizer = SpeechRecognizer.createSpeechRecognizer(ctx, wanted);
            } else if (SpeechRecognizer.isRecognitionAvailable(ctx)) {
                recognizer = SpeechRecognizer.createSpeechRecognizer(ctx);
            }
        } catch (Exception e) {
            recognizer = null;
        }
        if (recognizer == null) {
            // Not from inside listen(): the caller must finish first.
            main.post(() -> target.onBroken("تشخیص گفتار روی گوشی پیدا نشد. برنامهٔ Google را از Play Store نصب یا به‌روز کنید."));
            return;
        }
        String tag = persian ? "fa-IR" : "ko-KR";
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, tag)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, tag)
                .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, ctx.getPackageName())
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 4);
        if (!plain) {
            i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 700L);
            i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 700L);
            if (Build.VERSION.SDK_INT >= 33) {
                i.putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, hints.hints(persian));
            }
        }
        session = new Session(persian);
        recognizer.setRecognitionListener(session);
        session.expect(NO_SPEECH_MS);
        try {
            recognizer.startListening(i);
        } catch (Exception e) {
            session.onError(SpeechRecognizer.ERROR_CLIENT);
        }
    }

    private final class Session implements RecognitionListener {
        final boolean persian;
        boolean over, speech;
        List<String> partial = new ArrayList<>();
        private final Runnable timeout = this::timedOut;

        Session(boolean persian) {
            this.persian = persian;
        }

        void expect(long ms) {
            main.removeCallbacks(timeout);
            main.postDelayed(timeout, ms);
        }

        private void timedOut() {
            if (over) return;
            PhoneEars.this.cancel();
            report(partial);
        }

        /** The service ended the session. */
        private void end(List<String> words) {
            main.removeCallbacksAndMessages(null);
            over = true;
            session = null;
            report(words);
        }

        private void report(List<String> words) {
            if (words.isEmpty()) target.onNothing(speech);
            else target.onHeard(words);
        }

        private void retry(long delay) {
            boolean p = persian;
            cancel();
            main.postDelayed(() -> open(p), delay);
        }

        private void broken(String message) {
            failures = 0;
            cancel();
            target.onBroken(message);
        }

        private List<String> words(Bundle b) {
            List<String> out = new ArrayList<>();
            ArrayList<String> r = b == null ? null : b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
            if (r != null) for (String s : r) if (s != null && !s.trim().isEmpty() && !out.contains(s.trim())) out.add(s.trim());
            return out;
        }

        @Override
        public void onReadyForSpeech(Bundle params) { }

        @Override
        public void onBeginningOfSpeech() {
            if (over) return;
            speech = true;
            expect(NO_WORDS_MS);
            target.onSpeechStart();
        }

        @Override
        public void onRmsChanged(float db) {
            if (!over) level.onLevel(Math.max(0f, Math.min(1f, (db + 2f) / 12f)));
        }

        @Override
        public void onBufferReceived(byte[] buffer) { }

        @Override
        public void onEndOfSpeech() {
            if (over) return;
            expect(partial.isEmpty() ? NO_FINAL_MS : 2500);
            target.onSpeechEnd();
        }

        @Override
        public void onEvent(int type, Bundle params) { }

        @Override
        public void onPartialResults(Bundle b) {
            if (over) return;
            List<String> w = words(b);
            if (w.isEmpty()) return;
            speech = true;
            failures = 0;
            partial = w;
            expect(NO_FINAL_MS);
            target.onPartial(w.get(0));
        }

        @Override
        public void onResults(Bundle b) {
            if (over) return;
            failures = 0;
            List<String> w = words(b);
            end(w.isEmpty() ? partial : w);        // some services put the words only in partial results
        }

        @Override
        public void onError(int error) {
            if (over) return;
            if (!partial.isEmpty()) {              // words were heard: don't lose them
                end(partial);
                return;
            }
            switch (error) {
                case SpeechRecognizer.ERROR_NO_MATCH:
                case SpeechRecognizer.ERROR_SPEECH_TIMEOUT:
                    failures = 0;
                    end(partial);
                    return;
                case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS:
                    broken("اجازهٔ میکروفون به پُل یا برنامهٔ Google داده نشده است.");
                    return;
                case SpeechRecognizer.ERROR_NETWORK:
                case SpeechRecognizer.ERROR_NETWORK_TIMEOUT:
                case SpeechRecognizer.ERROR_SERVER:
                    if (++failures >= 5) broken("تشخیص گفتار به اینترنت وصل نمی‌شود. اینترنت را بررسی کنید.");
                    else retry(700L * failures);
                    return;
                case 12:   // ERROR_LANGUAGE_NOT_SUPPORTED
                case 13:   // ERROR_LANGUAGE_UNAVAILABLE
                    if (nextService()) retry(100);
                    else broken("تشخیص گفتار " + (persian ? "فارسی" : "کره‌ای") + " روی گوشی در دسترس نیست. "
                            + "در برنامهٔ Google › تنظیمات › صدا، این زبان را اضافه کنید.");
                    return;
                default:   // busy, client, disconnected…
                    failures++;
                    if (failures == 2) plain = true;
                    if (failures >= 4 && !nextService()) {
                        broken("تشخیص گفتار گوشی پاسخ نمی‌دهد (کد " + error + "). برنامهٔ Google را به‌روز کنید.");
                    } else {
                        retry(300L * Math.min(failures, 3));
                    }
            }
        }

        private boolean nextService() {
            int k = persian ? 1 : 0;
            if (service[k] + 1 >= services.size()) {
                service[k] = 0;                    // start over the next time the user taps
                return false;
            }
            service[k]++;
            failures = 0;
            return true;
        }
    }
}
