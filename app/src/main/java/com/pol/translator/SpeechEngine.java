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

import java.util.ArrayList;
import java.util.List;

/**
 * Streaming speech recognition (partial results while the person is still talking).
 *
 * Phones differ a lot (e.g. Xiaomi/HyperOS): a recognition service may not answer at all.
 * So we keep a list of the services on the phone, watch whether the chosen one responds,
 * and move on to the next one automatically, remembering the one that works.
 */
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
        /** Step-by-step log for the speech test in settings. */
        void onDebug(String line);
    }

    private static final String GSA = "com.google.android.googlequicksearchbox";
    private static final int WATCHDOG_MS = 3000;

    private final Context ctx;
    private final Prefs prefs;
    private final Listener l;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<ComponentName> services = new ArrayList<>();   // null entry = phone default

    private SpeechRecognizer rec;
    private int recService = -2;
    private NoisePipe pipe;
    private Lang lang = Lang.FA;
    private boolean active;
    private boolean usedAdvanced;
    private boolean gotResult;
    private boolean advancedBroken;
    private boolean auto;
    private boolean autoExtrasBroken;
    private boolean ready;
    private boolean proven;      // the current service has worked at least once
    private int servicesTried;
    private int hardFailures;
    private String lastDetected;

    private final Runnable watchdog = this::onWatchdog;

    SpeechEngine(Context ctx, Prefs prefs, Listener l) {
        this.ctx = ctx;
        this.prefs = prefs;
        this.l = l;
        findServices();
    }

    private void findServices() {
        services.clear();
        List<ComponentName> google = new ArrayList<>();
        List<ComponentName> others = new ArrayList<>();
        try {
            List<ResolveInfo> list = ctx.getPackageManager()
                    .queryIntentServices(new Intent(RecognitionService.SERVICE_INTERFACE), 0);
            if (list != null) {
                for (ResolveInfo ri : list) {
                    if (ri.serviceInfo == null) continue;
                    ComponentName cn = new ComponentName(ri.serviceInfo.packageName, ri.serviceInfo.name);
                    if (GSA.equals(cn.getPackageName())) google.add(0, cn);
                    else if (cn.getPackageName().contains("google")) google.add(cn);
                    else others.add(cn);
                }
            }
        } catch (Exception ignored) {
        }
        services.addAll(google);
        services.addAll(others);
        services.add(null);
    }

    private int serviceIndex() {
        int i = prefs.serviceIndex();
        return (i < 0 || i >= services.size()) ? 0 : i;
    }

    static String nameOf(ComponentName cn) {
        if (cn == null) return "پیش‌فرض گوشی";
        String p = cn.getPackageName();
        if (GSA.equals(p)) return "برنامهٔ Google";
        if ("com.google.android.tts".equals(p)) return "سرویس گفتار Google";
        return p;
    }

    String serviceName() {
        return nameOf(services.get(serviceIndex()));
    }

    String allServices() {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < services.size(); i++) {
            if (i > 0) b.append("، ");
            b.append(nameOf(services.get(i)));
        }
        return b.toString();
    }

    boolean available() {
        return services.size() > 1 || SpeechRecognizer.isRecognitionAvailable(ctx);
    }

    boolean isActive() {
        return active;
    }

    boolean isAuto() {
        return auto;
    }

    Lang lang() {
        return lang;
    }

    String lastDetected() {
        return lastDetected;
    }

    boolean advancedActive() {
        return Build.VERSION.SDK_INT >= 33 && prefs.advancedNoise() && !advancedBroken;
    }

    void start(Lang language) {
        servicesTried = 0;
        startInternal(language, false);
    }

    /**
     * @param autoDetect conversation mode: also accept the other language and report which one was
     *                   spoken (the caller decides by script / detected language).
     */
    void start(Lang language, boolean autoDetect) {
        servicesTried = 0;
        startInternal(language, autoDetect);
    }

    private void startInternal(Lang language, boolean autoDetect) {
        cancel();
        lang = language;
        auto = autoDetect;
        lastDetected = null;
        gotResult = false;
        usedAdvanced = false;
        ready = false;

        int idx = serviceIndex();
        if (rec == null || recService != idx) {
            if (rec != null) rec.destroy();
            ComponentName cn = services.get(idx);
            try {
                rec = cn != null ? SpeechRecognizer.createSpeechRecognizer(ctx, cn)
                        : SpeechRecognizer.createSpeechRecognizer(ctx);
                rec.setRecognitionListener(this);
                recService = idx;
            } catch (Exception e) {
                rec = null;
                l.onDebug("ساخت سرویس «" + nameOf(cn) + "» ناموفق: " + e.getMessage());
                nextService();
                return;
            }
        }
        l.onDebug("سرویس: " + nameOf(services.get(idx)) + " · زبان: " + language.tag + (autoDetect ? " · خودکار" : ""));

        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, language.tag);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, language.tag);
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
        i.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, ctx.getPackageName());
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, prefs.silenceMs());
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, prefs.silenceMs());
        if (autoDetect && !autoExtrasBroken) {
            Lang other = language.other();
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
                l.onDebug("حذف نویز پیشرفته: روشن");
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
            l.onDebug("شروع شنیدن ناموفق: " + e.getMessage());
            nextService();
            return;
        }
        main.removeCallbacks(watchdog);
        main.postDelayed(watchdog, WATCHDOG_MS);
        l.onListening(language);
    }

    /** The service didn't answer at all: try the next one on the phone. */
    private void onWatchdog() {
        if (!active || ready) return;
        l.onDebug("سرویس «" + serviceName() + "» در " + (WATCHDOG_MS / 1000) + " ثانیه پاسخ نداد");
        active = false;
        cleanupPipe();
        nextService();
    }

    private void nextService() {
        if (rec != null) {
            try {
                rec.destroy();
            } catch (Exception ignored) {
            }
            rec = null;
        }
        servicesTried++;
        if (servicesTried >= services.size()) {
            servicesTried = 0;
            l.onDebug("هیچ سرویس گفتاری پاسخ نداد");
            l.onIdle();
            l.onNeedCompat(lang);
            return;
        }
        proven = false;
        prefs.setServiceIndex((serviceIndex() + 1) % services.size());
        l.onDebug("امتحان سرویس بعدی: " + serviceName());
        final Lang lg = lang;
        final boolean a = auto;
        main.postDelayed(() -> startInternal(lg, a), 200);
    }

    /** Finish the sentence now and deliver the final result. */
    void stop() {
        if (rec != null && active) rec.stopListening();
        if (pipe != null) pipe.stop();
    }

    /** Abort without a result. */
    void cancel() {
        main.removeCallbacks(watchdog);
        if (rec != null && active) {
            try {
                rec.cancel();
            } catch (Exception ignored) {
            }
        }
        cleanupPipe();
        active = false;
    }

    /** Let go of the recognizer (and the microphone); it is created again when needed. */
    void release() {
        cancel();
        if (rec != null) {
            try {
                rec.destroy();
            } catch (Exception ignored) {
            }
            rec = null;
        }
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
        ready = true;
        proven = true;
        servicesTried = 0;
        main.removeCallbacks(watchdog);
        l.onDebug("میکروفون باز شد ✓ صحبت کنید");
    }

    @Override
    public void onBeginningOfSpeech() {
        ready = true;
        l.onDebug("شروع صحبت شنیده شد");
    }

    @Override
    public void onRmsChanged(float rmsdB) {
        ready = true;
        if (!usedAdvanced) l.onLevel(Math.max(0f, Math.min(1f, (rmsdB + 2f) / 12f)));
    }

    @Override
    public void onBufferReceived(byte[] buffer) {
    }

    @Override
    public void onEndOfSpeech() {
        l.onDebug("پایان صحبت");
        if (pipe != null) pipe.stop();
    }

    @Override
    public void onError(int error) {
        main.removeCallbacks(watchdog);
        if (!active) return;
        l.onDebug("خطا " + error + ": " + errorText(error));
        boolean wasAdvanced = usedAdvanced;
        final Lang lg = lang;
        final boolean wasAuto = auto;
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
            main.postDelayed(() -> startInternal(lg, wasAuto), 150);
            return;
        }
        boolean langProblem = error == 12 || error == 13;   // LANGUAGE_NOT_SUPPORTED / UNAVAILABLE
        if (wasAuto && !autoExtrasBroken && !gotResult && (langProblem || error == SpeechRecognizer.ERROR_CLIENT
                || error == SpeechRecognizer.ERROR_SERVER)) {
            // Some services refuse the "two languages at once" options: retry without them.
            autoExtrasBroken = true;
            l.onDebug("گزینه‌های تشخیص دوزبانه پشتیبانی نشد؛ بدون آن‌ها ادامه می‌دهیم");
            main.postDelayed(() -> startInternal(lg, true), 150);
            return;
        }
        if (langProblem && !gotResult) {
            nextService();
            return;
        }
        boolean hard = error == SpeechRecognizer.ERROR_CLIENT || error == SpeechRecognizer.ERROR_SERVER
                || error == SpeechRecognizer.ERROR_AUDIO || error == 10 || error == 11;
        if (hard) hardFailures++;
        if (wasAuto && (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)) {
            l.onIdle();   // silence in conversation mode: just listen again
            return;
        }
        if (wasAuto && proven) {
            l.onIdle();   // a working service hiccuped: just listen again, don't stop the conversation
            return;
        }
        if (hard && hardFailures >= 2) {
            hardFailures = 0;
            nextService();
            return;
        }
        l.onIdle();
        l.onMessage(errorText(error));
    }

    @Override
    public void onResults(Bundle results) {
        main.removeCallbacks(watchdog);
        gotResult = true;
        hardFailures = 0;
        active = false;
        cleanupPipe();
        ArrayList<String> r = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        String t = (r != null && !r.isEmpty()) ? r.get(0) : "";
        if (Build.VERSION.SDK_INT >= 34) lastDetected = results.getString(SpeechRecognizer.DETECTED_LANGUAGE);
        l.onDebug("نتیجه: " + t + (lastDetected != null ? "  [" + lastDetected + "]" : ""));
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
                return "اجازهٔ میکروفون لازم است (برای خود اپ و برنامهٔ Google)";
            case SpeechRecognizer.ERROR_RECOGNIZER_BUSY:
                return "سرویس گفتار مشغول است؛ دوباره امتحان کنید";
            case 12:
            case 13:
                return "زبان " + lang.label + " در این سرویس گفتار در دسترس نیست";
            default:
                return "خطای تشخیص گفتار (" + error + ")؛ دوباره امتحان کنید";
        }
    }
}
