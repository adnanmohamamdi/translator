package com.pol.translator;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.ResolveInfo;
import android.content.Intent;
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

import java.util.ArrayList;
import java.util.List;

/** Streaming speech recognition (partial results while the person is still talking). */
final class SpeechEngine implements RecognitionListener {

    interface Listener {
        void onListening(Lang lang);
        void onPartial(Lang lang, String text);
        void onFinal(Lang lang, String text);
        void onLevel(float level);
        void onIdle();
        void onMessage(String message);
        /** The in-app recognizer can't work on this phone: switch to Google's voice window. */
        void onNeedCompat(Lang lang);
    }

    private final Context ctx;
    private final Prefs prefs;
    private final Listener l;
    private final Handler main = new Handler(Looper.getMainLooper());

    private SpeechRecognizer rec;
    private NoisePipe pipe;
    private Lang lang = Lang.FA;
    private boolean active;
    private boolean usedAdvanced;
    private boolean gotResult;
    private boolean advancedBroken;
    private int hardFailures;
    private ComponentName service;
    private boolean auto;
    private String lastDetected;

    SpeechEngine(Context ctx, Prefs prefs, Listener l) {
        this.ctx = ctx;
        this.prefs = prefs;
        this.l = l;
        service = findGoogleService(ctx);
    }

    /** Prefer Google's recognizer (e.g. on Samsung the default one may not know Persian). */
    private static ComponentName findGoogleService(Context ctx) {
        try {
            List<ResolveInfo> list = ctx.getPackageManager()
                    .queryIntentServices(new Intent(RecognitionService.SERVICE_INTERFACE), 0);
            ComponentName fallback = null;
            for (ResolveInfo ri : list) {
                if (ri.serviceInfo == null) continue;
                String pkg = ri.serviceInfo.packageName;
                ComponentName cn = new ComponentName(pkg, ri.serviceInfo.name);
                if ("com.google.android.googlequicksearchbox".equals(pkg)) return cn;
                if (fallback == null && pkg.contains("google")) fallback = cn;
            }
            return fallback;
        } catch (Exception e) {
            return null;
        }
    }

    String serviceName() {
        if (service == null) return "پیش‌فرض گوشی";
        return "com.google.android.googlequicksearchbox".equals(service.getPackageName())
                ? "Google" : service.getPackageName();
    }

    boolean available() {
        return service != null || SpeechRecognizer.isRecognitionAvailable(ctx);
    }

    boolean isActive() {
        return active;
    }

    Lang lang() {
        return lang;
    }

    boolean advancedActive() {
        return Build.VERSION.SDK_INT >= 33 && prefs.advancedNoise() && !advancedBroken;
    }

    String lastDetected() {
        return lastDetected;
    }

    boolean isAuto() {
        return auto;
    }

    void start(Lang language) {
        start(language, false);
    }

    /**
     * @param autoDetect conversation mode: also accept the other language and report which one was
     *                   spoken (the caller decides by script / detected language).
     */
    void start(Lang language, boolean autoDetect) {
        cancel();
        lang = language;
        auto = autoDetect;
        lastDetected = null;
        gotResult = false;
        usedAdvanced = false;
        if (rec == null) {
            rec = service != null
                    ? SpeechRecognizer.createSpeechRecognizer(ctx, service)
                    : SpeechRecognizer.createSpeechRecognizer(ctx);
            rec.setRecognitionListener(this);
        }
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, language.tag);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, language.tag);
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
        i.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, ctx.getPackageName());
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, prefs.silenceMs());
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, prefs.silenceMs());
        if (autoDetect) {
            Lang other = language.other();
            // Google's recognizer accepts extra languages for the same utterance.
            i.putExtra("android.speech.extra.EXTRA_ADDITIONAL_LANGUAGES", new String[]{other.tag});
            if (Build.VERSION.SDK_INT >= 34) {
                ArrayList<String> both = new ArrayList<>();
                both.add(language.tag);
                both.add(other.tag);
                i.putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_DETECTION, true);
                i.putStringArrayListExtra(RecognizerIntent.EXTRA_LANGUAGE_DETECTION_ALLOWED_LANGUAGES, both);
                i.putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH, RecognizerIntent.LANGUAGE_SWITCH_BALANCED);
                i.putStringArrayListExtra(RecognizerIntent.EXTRA_LANGUAGE_SWITCH_ALLOWED_LANGUAGES, both);
            }
        }

        if (advancedActive()) {
            try {
                pipe = new NoisePipe(prefs.silenceMs(), new NoisePipe.Listener() {
                    @Override
                    public void onLevel(float level) {
                        l.onLevel(level);
                    }

                    @Override
                    public void onAutoEnd() {
                        if (active && rec != null) rec.stopListening();
                    }
                });
                ParcelFileDescriptor fd = pipe.start();
                i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, fd);
                i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1);
                i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT);
                i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, NoisePipe.RATE);
                usedAdvanced = true;
            } catch (Exception e) {
                cleanupPipe();
                advancedBroken = true;
            }
        }
        active = true;
        try {
            rec.startListening(i);
        } catch (Exception e) {
            active = false;
            cleanupPipe();
            l.onNeedCompat(language);
            return;
        }
        l.onListening(language);
    }

    /** Finish the sentence now and deliver the final result. */
    void stop() {
        if (rec != null && active) rec.stopListening();
        if (pipe != null) pipe.stop();
    }

    /** Abort without a result. */
    void cancel() {
        if (rec != null && active) rec.cancel();
        cleanupPipe();
        active = false;
    }

    void destroy() {
        cancel();
        if (rec != null) {
            rec.destroy();
            rec = null;
        }
    }

    private void cleanupPipe() {
        if (pipe != null) {
            pipe.stop();
            pipe.closeRead();
            pipe = null;
        }
    }

    @Override
    public void onReadyForSpeech(Bundle params) {
    }

    @Override
    public void onBeginningOfSpeech() {
    }

    @Override
    public void onRmsChanged(float rmsdB) {
        if (!usedAdvanced) l.onLevel(Math.max(0f, Math.min(1f, (rmsdB + 2f) / 12f)));
    }

    @Override
    public void onBufferReceived(byte[] buffer) {
    }

    @Override
    public void onEndOfSpeech() {
        if (pipe != null) pipe.stop();
    }

    @Override
    public void onError(int error) {
        if (!active) return;
        boolean wasAdvanced = usedAdvanced;
        final Lang lg = lang;
        active = false;
        cleanupPipe();
        if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || error == SpeechRecognizer.ERROR_CLIENT) {
            if (rec != null) {
                rec.destroy();
                rec = null;
            }
        }
        if (wasAdvanced && !gotResult
                && error != SpeechRecognizer.ERROR_NO_MATCH
                && error != SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                && error != SpeechRecognizer.ERROR_NETWORK
                && error != SpeechRecognizer.ERROR_NETWORK_TIMEOUT
                && error != SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
            advancedBroken = true;
            l.onMessage("حذف نویز پیشرفته با سرویس گفتار این گوشی سازگار نبود؛ حالت استاندارد فعال شد");
            final boolean wasAuto = auto;
            main.postDelayed(() -> start(lg, wasAuto), 150);
            return;
        }
        boolean hard = error == SpeechRecognizer.ERROR_CLIENT || error == SpeechRecognizer.ERROR_SERVER
                || error == SpeechRecognizer.ERROR_AUDIO || error == 10 /* TOO_MANY_REQUESTS */
                || error == 11 /* SERVER_DISCONNECTED */ || error == 12 || error == 13;
        if (hard) hardFailures++;
        if (auto && (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)) {
            l.onIdle();   // silence in conversation mode: just listen again
            return;
        }
        l.onIdle();
        if (hard && (hardFailures >= 2 || error == 12 || error == 13)) {
            hardFailures = 0;
            l.onNeedCompat(lg);
            return;
        }
        l.onMessage(errorText(error));
    }

    @Override
    public void onResults(Bundle results) {
        gotResult = true;
        hardFailures = 0;
        active = false;
        cleanupPipe();
        ArrayList<String> r = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        String t = (r != null && !r.isEmpty()) ? r.get(0) : "";
        if (Build.VERSION.SDK_INT >= 34) lastDetected = results.getString(SpeechRecognizer.DETECTED_LANGUAGE);
        if (t != null && !t.trim().isEmpty()) l.onFinal(lang, t.trim());
        else if (!auto) l.onMessage("صدایی تشخیص داده نشد");
        l.onIdle();
    }

    @Override
    public void onPartialResults(Bundle partialResults) {
        ArrayList<String> r = partialResults.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        if (r != null && !r.isEmpty() && r.get(0) != null && !r.get(0).trim().isEmpty()) {
            gotResult = true;
            l.onPartial(lang, r.get(0).trim());
        }
    }

    @Override
    public void onEvent(int eventType, Bundle params) {
    }

    private String errorText(int error) {
        switch (error) {
            case SpeechRecognizer.ERROR_NETWORK:
            case SpeechRecognizer.ERROR_NETWORK_TIMEOUT:
                return "اینترنت ضعیف است؛ تشخیص گفتار به اینترنت یا بستهٔ آفلاین گوگل نیاز دارد";
            case SpeechRecognizer.ERROR_NO_MATCH:
                return "متوجه نشدم؛ لطفاً دوباره و واضح‌تر بگویید";
            case SpeechRecognizer.ERROR_SPEECH_TIMEOUT:
                return "صدایی شنیده نشد";
            case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS:
                return "اجازهٔ میکروفون لازم است";
            case SpeechRecognizer.ERROR_RECOGNIZER_BUSY:
                return "سرویس گفتار مشغول است؛ دوباره امتحان کنید";
            case 12: // ERROR_LANGUAGE_NOT_SUPPORTED
            case 13: // ERROR_LANGUAGE_UNAVAILABLE
                return "زبان " + lang.label + " در سرویس گفتار این گوشی در دسترس نیست؛ برنامهٔ Google را به‌روز کنید";
            default:
                return "خطای تشخیص گفتار (" + error + ")؛ دوباره امتحان کنید";
        }
    }
}
