package com.pol.translator;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.media.AudioFormat;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.speech.RecognitionListener;
import android.speech.RecognitionService;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;

import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * Lets the phone's free speech service listen to recordings of this app instead of the microphone (Android 13+),
 * so the app itself can keep listening without a gap. Finds out which installed service can do that.
 */
final class RecordedEars {

    interface Result {
        void onWords(String text);
        void onNothing();
        void onError(String message);
        void onUnsupported();
    }

    interface Memory {
        String audioService();
        void setAudioService(String s);
    }

    private final Context ctx;
    private final PhoneEars.Hints hints;
    private final Memory memory;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ArrayDeque<Job> queue = new ArrayDeque<>();
    private List<ComponentName> services;
    private Job now;
    private boolean proven;
    private int fruitless;

    RecordedEars(Context ctx, PhoneEars.Hints hints, Memory memory) {
        this.ctx = ctx;
        this.hints = hints;
        this.memory = memory;
    }

    static boolean possible() {
        return Build.VERSION.SDK_INT >= 33;
    }

    private void load() {
        if (services != null) return;
        services = new ArrayList<>();
        if (PhoneEars.only != null) {
            services.add(PhoneEars.only);
            return;
        }
        for (ResolveInfo r : ctx.getPackageManager().queryIntentServices(new Intent(RecognitionService.SERVICE_INTERFACE), 0)) {
            if (r.serviceInfo == null) continue;
            ComponentName c = new ComponentName(r.serviceInfo.packageName, r.serviceInfo.name);
            int at = 0;
            while (at < services.size() && rank(services.get(at)) <= rank(c)) at++;
            services.add(at, c);
        }
    }

    private int rank(ComponentName c) {
        if (c.flattenToString().equals(memory.audioService())) return 0;
        switch (c.getPackageName()) {
            case "com.google.android.tts": return 1;                  // Speech Services by Google takes recordings
            case "com.google.android.googlequicksearchbox": return 2;
            case "com.google.android.as": return 4;                   // on the phone only: no Persian
            default: return 3;
        }
    }

    /** @return "cancel" */
    Runnable recognize(byte[] pcm, boolean persian, Result r) {
        load();
        Job j = new Job(pcm, persian, r);
        queue.add(j);
        main.post(this::next);
        return j::cancel;
    }

    private void next() {
        if (now != null) return;
        now = queue.poll();
        if (now != null) now.start();
    }

    private final class Job implements Runnable {
        final byte[] pcm;
        final boolean persian;
        final Result result;
        private boolean over;
        private int which, retries;
        private Session session;

        Job(byte[] pcm, boolean persian, Result result) {
            this.pcm = pcm;
            this.persian = persian;
            this.result = result;
        }

        void cancel() {
            if (over) return;
            over = true;
            queue.remove(this);
            close();
            if (now == this) {
                now = null;
                main.post(RecordedEars.this::next);
            }
        }

        private void close() {
            main.removeCallbacks(this);
            if (session != null) session.close();
            session = null;
        }

        private void end(Runnable report) {
            if (over) return;
            over = true;
            close();
            now = null;
            report.run();
            next();
        }

        void start() {
            if (over) return;
            close();
            if (which >= services.size()) {
                if (proven || ++fruitless < 2) end(result::onNothing);
                else end(result::onUnsupported);
                return;
            }
            try {
                session = new Session(this, services.get(which));
                main.postDelayed(this, 7000 + pcm.length / 32);       // generous: the length of the recording and 7 s
            } catch (Exception e) {
                which++;
                main.post(this::start);
            }
        }

        /** The service never answered. */
        @Override
        public void run() {
            if (over) return;
            if (!session.partial.isEmpty()) words(session.partial);
            else other();
        }

        void words(String text) {
            proven = true;
            fruitless = 0;
            memory.setAudioService(services.get(which).flattenToString());
            end(() -> result.onWords(text));
        }

        /** This service heard nothing in it. Until one has proven itself, ask the next. */
        void other() {
            if (proven && retries++ == 0) {
                end(result::onNothing);
                return;
            }
            which++;
            retries = 0;
            start();
        }

        void failed(int error) {
            if (over) return;
            switch (error) {
                case SpeechRecognizer.ERROR_NO_MATCH:
                case SpeechRecognizer.ERROR_SPEECH_TIMEOUT:
                    if (proven) end(result::onNothing);
                    else other();
                    return;
                case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS:
                    end(() -> result.onError("اجازهٔ میکروفون به برنامهٔ Google داده نشده است."));
                    return;
                case SpeechRecognizer.ERROR_NETWORK:
                case SpeechRecognizer.ERROR_NETWORK_TIMEOUT:
                case SpeechRecognizer.ERROR_SERVER:
                    if (retries++ < 2) again(500L * retries);
                    else if (proven || which + 1 >= services.size()) end(() -> result.onError("تشخیص گفتار به اینترنت وصل نشد"));
                    else other();
                    return;
                case 12:                                              // language not supported
                case 13:                                              // language not downloaded
                    which++;
                    retries = 0;
                    start();
                    return;
                default:                                              // busy, disconnected, …
                    if (retries++ < 3) again(250L * retries);
                    else other();
            }
        }

        private void again(long ms) {
            close();
            main.postDelayed(this::start, ms);
        }
    }

    private final class Session implements RecognitionListener {
        private final Job job;
        private final SpeechRecognizer recognizer;
        private final ParcelFileDescriptor source;
        private boolean closed;
        String partial = "";

        Session(Job job, ComponentName service) throws Exception {
            this.job = job;
            ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
            source = pipe[0];
            Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, job.persian ? "fa-IR" : "ko-KR")
                    .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, ctx.getPackageName())
                    .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pipe[0])
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, 16000)
                    .putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, hints.hints(job.persian));
            recognizer = SpeechRecognizer.createSpeechRecognizer(ctx, service);
            recognizer.setRecognitionListener(this);
            recognizer.startListening(i);
            byte[] pcm = job.pcm;
            new Thread(() -> {
                try (OutputStream o = new ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])) {
                    o.write(pcm);
                    o.write(new byte[32000]);                         // a second of silence ends the sentence
                } catch (Exception ignored) {
                    // the service closed its end: it has heard enough
                }
            }).start();
        }

        void close() {
            if (closed) return;
            closed = true;
            try {
                recognizer.cancel();
                recognizer.destroy();
                source.close();
            } catch (Exception ignored) {
            }
        }

        private String best(Bundle b) {
            ArrayList<String> r = b == null ? null : b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
            return r == null || r.isEmpty() || r.get(0) == null ? "" : r.get(0).trim();
        }

        @Override
        public void onResults(Bundle b) {
            if (closed) return;
            String t = best(b);
            if (t.isEmpty()) t = partial;
            if (t.isEmpty()) job.failed(SpeechRecognizer.ERROR_NO_MATCH);
            else job.words(t);
        }

        @Override
        public void onPartialResults(Bundle b) {
            String t = best(b);
            if (!t.isEmpty()) partial = t;
        }

        @Override
        public void onError(int error) {
            if (closed) return;
            if (partial.isEmpty()) job.failed(error);
            else job.words(partial);
        }

        @Override public void onReadyForSpeech(Bundle p) { }
        @Override public void onBeginningOfSpeech() { }
        @Override public void onRmsChanged(float v) { }
        @Override public void onBufferReceived(byte[] b) { }
        @Override public void onEndOfSpeech() { }
        @Override public void onEvent(int t, Bundle p) { }
    }
}
