package com.pol.translator;

import android.os.Handler;
import android.os.Looper;
import android.util.Base64;

import com.google.mlkit.common.model.DownloadConditions;
import com.google.mlkit.nl.translate.TranslateLanguage;
import com.google.mlkit.nl.translate.Translation;
import com.google.mlkit.nl.translate.Translator;
import com.google.mlkit.nl.translate.TranslatorOptions;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Two translation paths:
 *  - quick: ML Kit, on the phone, works offline, very low latency (used for live partial text);
 *  - final: Claude API (if the user entered a key), context-aware and much more accurate.
 *    Falls back to ML Kit automatically on any error.
 */
public final class TranslationEngine {

    public interface Callback {
        /** @param english English translation ("" if turned off or unavailable) */
        void onResult(String text, String english, boolean fromLlm);
        void onError(String message);
    }

    public interface ModelCallback {
        void onStatus(String status, boolean ready);
    }

    private final Prefs prefs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newFixedThreadPool(2);
    private final ExecutorService audioIo = Executors.newSingleThreadExecutor();
    private final Translator koToFa;
    private final Translator faToKo;
    private final Translator koToEn;
    private final Translator faToEn;
    private final ArrayList<String[]> history = new ArrayList<>();
    private volatile boolean modelsReady = false;

    public TranslationEngine(Prefs prefs) {
        this.prefs = prefs;
        koToFa = Translation.getClient(new TranslatorOptions.Builder()
                .setSourceLanguage(TranslateLanguage.KOREAN)
                .setTargetLanguage(TranslateLanguage.PERSIAN)
                .build());
        faToKo = Translation.getClient(new TranslatorOptions.Builder()
                .setSourceLanguage(TranslateLanguage.PERSIAN)
                .setTargetLanguage(TranslateLanguage.KOREAN)
                .build());
        koToEn = Translation.getClient(new TranslatorOptions.Builder()
                .setSourceLanguage(TranslateLanguage.KOREAN)
                .setTargetLanguage(TranslateLanguage.ENGLISH)
                .build());
        faToEn = Translation.getClient(new TranslatorOptions.Builder()
                .setSourceLanguage(TranslateLanguage.PERSIAN)
                .setTargetLanguage(TranslateLanguage.ENGLISH)
                .build());
    }

    public boolean modelsReady() {
        return modelsReady;
    }

    public void prepareModels(final ModelCallback cb) {
        final DownloadConditions cond = new DownloadConditions.Builder().build();
        cb.onStatus("در حال آماده‌سازی مدل‌های ترجمهٔ آفلاین… (فقط بار اول، نیاز به اینترنت)", false);
        koToFa.downloadModelIfNeeded(cond)
                .addOnSuccessListener(v -> faToKo.downloadModelIfNeeded(cond)
                        .addOnSuccessListener(v2 -> {
                            modelsReady = true;
                            cb.onStatus("آماده — مدل‌های آفلاین نصب هستند", true);
                            koToEn.downloadModelIfNeeded(cond);
                            faToEn.downloadModelIfNeeded(cond);
                        })
                        .addOnFailureListener(e -> cb.onStatus("دانلود مدل فارسی→کره‌ای ناموفق بود؛ اینترنت را بررسی کنید", false)))
                .addOnFailureListener(e -> cb.onStatus("دانلود مدل کره‌ای→فارسی ناموفق بود؛ اینترنت را بررسی کنید", false));
    }

    /**
     * Fast on-device translation (plus English, in parallel, if turned on).
     * If the offline models aren't ready (or fail) and an AI key is set, the AI service is used instead.
     */
    public void translateQuick(String text, Lang from, final Callback cb) {
        quick(text, from, cb, true);
    }

    private void quick(final String text, final Lang from, final Callback cb, final boolean allowLlm) {
        if (text == null || text.trim().isEmpty()) return;
        if (!modelsReady && allowLlm && prefs.hasLlm()) {
            llmAsync(text, from, cb);
            return;
        }
        Translator t = from == Lang.KO ? koToFa : faToKo;
        final boolean withEn = prefs.showEnglish();
        final String[] res = new String[]{null, ""};
        final int[] left = new int[]{withEn ? 2 : 1};
        final boolean[] failed = new boolean[]{false};
        final Runnable done = () -> {
            if (--left[0] == 0 && !failed[0]) cb.onResult(res[0], res[1], false);
        };
        t.translate(text)
                .addOnSuccessListener(r -> {
                    res[0] = r;
                    done.run();
                })
                .addOnFailureListener(e -> {
                    failed[0] = true;
                    if (allowLlm && prefs.hasLlm()) {
                        llmAsync(text, from, cb);
                        return;
                    }
                    cb.onError(modelsReady
                            ? "خطای ترجمهٔ آفلاین: " + e.getMessage()
                            : "مدل‌های آفلاین هنوز آماده نیستند (یا کلید Gemini را در تنظیمات وارد کنید)");
                });
        if (withEn) {
            (from == Lang.KO ? koToEn : faToEn).translate(text)
                    .addOnSuccessListener(r -> {
                        res[1] = r;
                        done.run();
                    })
                    .addOnFailureListener(e -> done.run());
        }
    }

    /** Best-quality translation for a finished sentence. */
    public void translateFinal(final String text, final Lang from, boolean force, final Callback cb) {
        final String key = prefs.llmKey();
        boolean useLlm = prefs.hasLlm() && (force || prefs.mode() != Prefs.MODE_FAST);
        if (!useLlm) {
            translateQuick(text, from, cb);
            return;
        }
        io.execute(() -> {
            try {
                final String[] r = callLlm(text, from, key);
                main.post(() -> cb.onResult(r[0], r[1], true));
            } catch (Exception e) {
                main.post(() -> quick(text, from, cb, false));   // offline fallback, never back to the AI
            }
        });
    }

    /** AI translation without offline fallback (used when the offline models can't help). */
    private void llmAsync(final String text, final Lang from, final Callback cb) {
        final String key = prefs.llmKey();
        io.execute(() -> {
            try {
                final String[] r = callLlm(text, from, key);
                main.post(() -> cb.onResult(r[0], r[1], true));
            } catch (Exception e) {
                final String m = netMessage(e);
                main.post(() -> cb.onError(m));
            }
        });
    }

    /** Checks the AI service with a short request (own thread: never waits behind other requests). */
    public void testKey(final Callback cb) {
        final String key = prefs.llmKey();
        if (key.isEmpty()) {
            cb.onError("کلیدی وارد نشده است");
            return;
        }
        new Thread(() -> {
            try {
                if (prefs.useGemini()) {
                    geminiAvailable = null;
                    geminiBadUntil.clear();
                    listGeminiModels(key);
                }
                long t0 = System.currentTimeMillis();
                final String[] r = callLlm("안녕하세요, 만나서 반갑습니다.", Lang.KO, key);
                final long ms = System.currentTimeMillis() - t0;
                final String info = prefs.useGemini() ? "مدل: " + lastModel + " · " + String.format(java.util.Locale.US, "%.1f", ms / 1000.0) + " ثانیه" : "";
                main.post(() -> cb.onResult(r[0] + (info.isEmpty() ? "" : "\n" + info), r[1], true));
            } catch (Exception e) {
                final String fm = netMessage(e);
                main.post(() -> cb.onError(fm));
            }
        }, "pol-testkey").start();
    }

    /** Only the newest request is answered (typing in the text screen). */
    private final java.util.concurrent.atomic.AtomicInteger latestSeq = new java.util.concurrent.atomic.AtomicInteger();

    public void translateLatest(final String text, final Lang from, final Callback cb) {
        final int seq = latestSeq.incrementAndGet();
        translateQuick(text, from, new Callback() {
            @Override
            public void onResult(String t, String english, boolean llm) {
                if (seq == latestSeq.get()) cb.onResult(t, english, llm);
            }

            @Override
            public void onError(String message) {
                if (seq == latestSeq.get()) cb.onError(message);
            }
        });
    }

    /** Runs a check of the AI service and returns a short report line (background thread). */
    public String diagnoseAi() {
        StringBuilder b = new StringBuilder();
        String key = prefs.llmKey();
        if (key.isEmpty()) return "هوش مصنوعی: کلیدی وارد نشده";
        try {
            if (prefs.useGemini()) {
                geminiAvailable = null;
                geminiBadUntil.clear();
                long t = System.currentTimeMillis();
                List<String> ms = listGeminiModels(key);
                b.append("Gemini: کلید معتبر ✓ (").append(System.currentTimeMillis() - t).append(" ms)\n");
                b.append("مدل‌های سریع در دسترس: ").append(ms.isEmpty() ? "هیچ" : TextUtilsJoin(ms, 5)).append('\n');
            }
            long t0 = System.currentTimeMillis();
            String[] r = callLlm("감사합니다", Lang.KO, key);
            b.append("ترجمهٔ آزمایشی ✓ ").append(System.currentTimeMillis() - t0).append(" ms")
                    .append(prefs.useGemini() ? " با " + lastModel : "").append(" ← ").append(r[0]);
        } catch (Exception e) {
            b.append("هوش مصنوعی ✗ ").append(netMessage(e));
        }
        return b.toString();
    }

    private static String TextUtilsJoin(List<String> l, int max) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < l.size() && i < max; i++) {
            if (i > 0) b.append("، ");
            b.append(l.get(i));
        }
        return b.toString();
    }

    /** Which offline models are on the phone (background thread). */
    public String diagnoseOffline() {
        try {
            java.util.Set<com.google.mlkit.nl.translate.TranslateRemoteModel> set = com.google.android.gms.tasks.Tasks.await(
                    com.google.mlkit.common.model.RemoteModelManager.getInstance()
                            .getDownloadedModels(com.google.mlkit.nl.translate.TranslateRemoteModel.class),
                    10, java.util.concurrent.TimeUnit.SECONDS);
            StringBuilder b = new StringBuilder();
            for (com.google.mlkit.nl.translate.TranslateRemoteModel m : set) {
                if (b.length() > 0) b.append("، ");
                b.append(m.getLanguage());
            }
            boolean ok = b.toString().contains("fa") && b.toString().contains("ko");
            return "مدل‌های آفلاین " + (ok ? "✓ " : "✗ ") + (b.length() == 0 ? "هیچ مدلی دانلود نشده" : b.toString())
                    + (ok ? "" : " (فارسی fa و کره‌ای ko لازم است؛ با کلید Gemini نیازی به آن‌ها نیست)");
        } catch (Exception e) {
            return "مدل‌های آفلاین ✗ " + e.getMessage();
        }
    }

    private static String netMessage(Exception e) {
        String m = e.getMessage();
        if (e instanceof java.net.UnknownHostException) return "به سرور وصل نشد؛ اینترنت یا آدرس سرویس را بررسی کنید";
        if (e instanceof java.net.SocketTimeoutException) return "سرور جواب نداد (زمان تمام شد)";
        return m == null ? e.getClass().getSimpleName() : m;
    }

    public void addHistory(Lang from, String original) {
        synchronized (history) {
            history.add(new String[]{from.english + " speaker", original});
            while (history.size() > 8) history.remove(0);
        }
    }

    public void close() {
        koToFa.close();
        faToKo.close();
        koToEn.close();
        faToEn.close();
        io.shutdown();
        audioIo.shutdown();
    }

    // ------------------------------------------------------------------ prompts

    private static final String EN_MARK = "###EN###";

    private String registerFor(Lang to) {
        boolean formal = prefs.formal();
        if (to == Lang.KO) {
            return formal
                    ? "Korean: FORMAL register — natural polite, respectful Korean (존댓말 with -습니다/-요 endings, honorifics where appropriate)."
                    : "Korean: FRIENDLY register — natural casual, friendly Korean (반말, as between close friends).";
        }
        return formal
                ? "Persian: FORMAL register — polite, respectful Persian in Persian script, addressing the listener as «شما», as in an office, with a doctor or a stranger (natural, not stiff)."
                : "Persian: FRIENDLY register — warm, colloquial everyday Persian (محاوره‌ای و خودمانی) in Persian script, addressing the listener as «تو», as between friends.";
    }

    private String englishRegister() {
        return prefs.formal() ? "polite, professional English" : "casual, friendly English";
    }

    private String contextBlock() {
        if (prefs.mode() != Prefs.MODE_ACCURATE) return "";
        StringBuilder user = new StringBuilder();
        synchronized (history) {
            if (!history.isEmpty()) {
                user.append("Earlier in this conversation (context only, do not translate):\n");
                for (String[] h : history) user.append(h[0]).append(": ").append(h[1]).append('\n');
                user.append('\n');
            }
        }
        return user.toString();
    }

    private String textSystem(Lang from) {
        Lang to = from.other();
        StringBuilder sys = new StringBuilder();
        sys.append("You are an expert live interpreter between Korean and Persian (Farsi). ")
                .append("Translate the speaker's utterance from ").append(from.english)
                .append(" into ").append(to.english).append(". ")
                .append("Output ONLY the translation: no quotes, notes, romanization or explanations. ")
                .append("Preserve meaning, names, numbers, dates and units exactly. ")
                .append("The input comes from speech recognition and may contain recognition errors or missing punctuation; ")
                .append("infer the most likely intended meaning, using the conversation context if given. ")
                .append(registerFor(to)).append(" Apply this register even if the speaker used a different one. ");
        if (prefs.showEnglish()) {
            sys.append("After the translation, write a line containing only ").append(EN_MARK)
                    .append(" and then an accurate English translation of the same utterance in ")
                    .append(englishRegister()).append(" (for the user to double-check). ");
        }
        return sys.toString();
    }

    private static String[] splitEnglish(String r) {
        String en = "";
        int k = r.indexOf(EN_MARK);
        if (k >= 0) {
            en = r.substring(k + EN_MARK.length()).trim();
            r = r.substring(0, k).trim();
        }
        return new String[]{r, en};
    }

    /** @return {translation, english} */
    private String[] callLlm(String text, Lang from, String key) throws Exception {
        String sys = textSystem(from);
        String ctx = contextBlock();
        String user = ctx.isEmpty() ? text : ctx + "Translate this new utterance:\n" + text;
        String r = prefs.useGemini()
                ? callGemini(sys, textParts(user), false, key)
                : callAnthropic(sys, user, key);
        String[] out = splitEnglish(r.trim());
        if (out[0].isEmpty()) throw new IOException("empty response");
        return out;
    }

    private static JSONArray textParts(String text) throws Exception {
        JSONArray parts = new JSONArray();
        JSONObject t = new JSONObject();
        t.put("text", text);
        parts.put(t);
        return parts;
    }

    // ------------------------------------------------------------------ audio (Gemini)

    public interface AudioCallback {
        void onResult(Lang lang, String text, String translation, String english);
        void onNothing();
        void onError(String message);
    }

    /**
     * One request does everything: hears the clip, detects Korean/Persian, transcribes,
     * translates (in the chosen register) and gives English. Clips are processed in order.
     */
    private volatile long onlinePausedUntil = 0;

    /** False for a little while after the online service was busy/unreachable (we stay offline meanwhile). */
    public boolean onlineAvailable() {
        return System.currentTimeMillis() >= onlinePausedUntil;
    }

    public void transcribeTranslate(final byte[] pcm, final Lang expected, final boolean forced, final AudioCallback cb) {
        final String key = prefs.geminiKey();
        final long queuedAt = System.currentTimeMillis();
        audioIo.execute(() -> {
            if (System.currentTimeMillis() - queuedAt > 8000) {   // too old to be useful: skip, keep up with the talk
                main.post(cb::onNothing);
                return;
            }
            try {
                JSONObject r = geminiAudio(pcm, expected, forced, key, 9000);
                String lg = r.optString("lang", "none").toLowerCase();
                final String text = r.optString("text", "").trim();
                final String tr = r.optString("translation", "").trim();
                final String en = r.optString("english", "").trim();
                if (text.isEmpty() || tr.isEmpty() || (!forced && !(lg.startsWith("ko") || lg.startsWith("fa")))) {
                    main.post(cb::onNothing);
                    return;
                }
                final Lang L = forced ? expected : (lg.startsWith("ko") ? Lang.KO : Lang.FA);
                main.post(() -> cb.onResult(L, text, tr, en));
            } catch (Exception e) {
                String m0 = netMessage(e);
                if (!(m0.contains("کلید") && m0.contains("نامعتبر"))) {
                    onlinePausedUntil = System.currentTimeMillis() + 20000;   // busy/slow: stay offline for 20 s
                }
                final String m = m0;
                main.post(() -> cb.onError(m));
            }
        });
    }

    /** Offline-only translation (never waits for the network); answers only the newest request. */
    private final java.util.concurrent.atomic.AtomicInteger offlineSeq = new java.util.concurrent.atomic.AtomicInteger();

    public void translateOfflineLatest(final String text, final Lang from, final Callback cb) {
        final int seq = offlineSeq.incrementAndGet();
        quick(text, from, new Callback() {
            @Override
            public void onResult(String t, String english, boolean llm) {
                if (seq == offlineSeq.get()) cb.onResult(t, english, llm);
            }

            @Override
            public void onError(String message) {
            }
        }, false);
    }

    public void translateOffline(final String text, final Lang from, final Callback cb) {
        quick(text, from, cb, false);
    }

    private JSONObject geminiAudio(byte[] pcm, Lang expected, boolean forced, String key, long budgetMs) throws Exception {
        String sys = "You are an expert live interpreter between Korean and Persian (Farsi). "
                + "You receive one short audio clip of a person speaking either Korean or Persian, possibly with background noise "
                + "or other people talking far away. "
                + "1) Transcribe exactly what the main (closest, loudest) speaker said, in its original language and native script "
                + "(Hangul for Korean, Persian script for Persian). "
                + "2) Translate it into the other language (Korean→Persian or Persian→Korean), preserving meaning, names, numbers and units. "
                + registerFor(Lang.KO) + " " + registerFor(Lang.FA)
                + " Apply the register even if the speaker used a different one. "
                + "3) Translate it into " + englishRegister() + ". "
                + "Respond ONLY with JSON: {\"lang\": \"ko\" or \"fa\" or \"none\", \"text\": transcript, "
                + "\"translation\": translation into the other language, \"english\": English translation}. "
                + "Use \"none\" with empty strings if there is no clear speech (only noise, music, coughing) "
                + "or the speech is in another language.";
        String hint = contextBlock() + (forced
                ? "The speaker is speaking " + expected.english + ". Transcribe it as " + expected.english
                + " and translate it into " + expected.other().english + "."
                : "Likely language of this clip: " + expected.english
                + " (the speakers take turns, but decide from the audio itself).");
        JSONArray parts = new JSONArray();
        JSONObject audio = new JSONObject();
        JSONObject inline = new JSONObject();
        inline.put("mimeType", "audio/wav");
        inline.put("data", Base64.encodeToString(VoiceSegmenter.wav(pcm), Base64.NO_WRAP));
        audio.put("inlineData", inline);
        parts.put(audio);
        JSONObject t = new JSONObject();
        t.put("text", hint);
        parts.put(t);
        String r = callGemini(sys, parts, true, key, budgetMs).trim();
        if (r.startsWith("```")) {
            r = r.replaceAll("^```[a-zA-Z]*", "").replaceAll("```$", "").trim();
        }
        int a = r.indexOf('{');
        int b = r.lastIndexOf('}');
        if (a >= 0 && b > a) r = r.substring(a, b + 1);
        return new JSONObject(r);
    }

    // ------------------------------------------------------------------ HTTP

    private volatile boolean geminiThinkingOk = true;
    private volatile List<String> geminiAvailable = null;          // from models.list, for this key
    private final Map<String, Long> geminiBadUntil = new ConcurrentHashMap<>();
    private static final long GEMINI_BUDGET_MS = 25000;

    /** Asks Google which models this key can use (so we never guess model names). */
    public List<String> listGeminiModels(String key) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(
                "https://generativelanguage.googleapis.com/v1beta/models?pageSize=200").openConnection();
        try {
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(12000);
            conn.setRequestProperty("x-goog-api-key", key);
            int code = conn.getResponseCode();
            String resp = readAll(code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream());
            if (code < 200 || code >= 300) throw new IOException(explainGemini(code, shortError(resp)));
            JSONArray arr = new JSONObject(resp).optJSONArray("models");
            List<String> out = new ArrayList<>();
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject m = arr.getJSONObject(i);
                    String name = m.optString("name", "");
                    if (name.startsWith("models/")) name = name.substring(7);
                    JSONArray methods = m.optJSONArray("supportedGenerationMethods");
                    boolean gen = false;
                    if (methods != null) {
                        for (int k = 0; k < methods.length(); k++) {
                            if ("generateContent".equals(methods.optString(k))) gen = true;
                        }
                    }
                    String low = name.toLowerCase();
                    if (!gen || !low.startsWith("gemini") || !low.contains("flash")) continue;
                    if (low.contains("tts") || low.contains("image") || low.contains("live") || low.contains("audio")
                            || low.contains("embedding") || low.contains("thinking") || low.contains("computer")) continue;
                    out.add(name);
                }
            }
            // Fastest useful first: newest non-lite stable, then lite, then previews.
            Collections.sort(out, (a, b) -> Double.compare(score(b), score(a)));
            geminiAvailable = out;
            return out;
        } finally {
            conn.disconnect();
        }
    }

    private static double score(String name) {
        String n = name.toLowerCase();
        double v = 0;
        Matcher mt = Pattern.compile("gemini-(\\d+(?:\\.\\d+)?)").matcher(n);
        if (mt.find()) {
            try {
                v = Double.parseDouble(mt.group(1));
            } catch (Exception ignored) {
            }
        }
        double sc = v * 10;
        if (n.contains("lite")) sc -= 4;
        if (n.contains("preview") || n.contains("exp")) sc -= 25;
        if (n.matches(".*-\\d{3}$") || n.matches(".*-\\d{2}-\\d{4}$")) sc -= 1;   // dated snapshot
        if (n.endsWith("-latest")) sc -= 2;
        return sc;
    }

    /** Models tried in order. Busy (503/429) models rest for 30 s; missing ones are skipped. */
    private List<String> geminiModels() {
        LinkedHashSet<String> m = new LinkedHashSet<>();
        List<String> avail = geminiAvailable;
        String working = prefs.geminiWorkingModel();
        String chosen = prefs.geminiModel();
        if (!working.isEmpty() && (avail == null || avail.contains(working))) m.add(working);
        if (avail == null || avail.contains(chosen)) m.add(chosen);
        if (avail != null) {
            for (int i = 0; i < avail.size() && i < 4; i++) m.add(avail.get(i));
        } else {
            m.add("gemini-3.5-flash");
            m.add("gemini-3.1-flash-lite");
        }
        long now = System.currentTimeMillis();
        List<String> out = new ArrayList<>();
        for (String x : m) {
            Long until = geminiBadUntil.get(x);
            if (until == null || until < now) out.add(x);
        }
        if (out.isEmpty()) out.addAll(m);   // everything is resting: try anyway
        return out;
    }

    private static final class HttpFail extends IOException {
        final int code;
        final String body;

        HttpFail(int code, String body) {
            super("HTTP " + code);
            this.code = code;
            this.body = body;
        }
    }

    private String callGemini(String sys, JSONArray parts, boolean json, String key) throws Exception {
        return callGemini(sys, parts, json, key, GEMINI_BUDGET_MS);
    }

    private String callGemini(String sys, JSONArray parts, boolean json, String key, long budgetMs) throws Exception {
        if (geminiAvailable == null) {
            try {
                listGeminiModels(key);
            } catch (Exception ignored) {
                // fall back to known names
            }
        }
        long deadline = System.currentTimeMillis() + budgetMs;
        HttpFail last = null;
        Exception lastNet = null;
        for (String model : geminiModels()) {
            for (int attempt = 0; attempt < 2; attempt++) {
                if (System.currentTimeMillis() > deadline) break;
                try {
                    String r = geminiOnce(model, sys, parts, json, key);
                    if (!model.equals(prefs.geminiWorkingModel())) prefs.setGeminiWorkingModel(model);
                    lastModel = model;
                    return r;
                } catch (HttpFail f) {
                    last = f;
                    String low = f.body.toLowerCase();
                    if (f.code == 400 && geminiThinkingOk && low.contains("think")) {
                        geminiThinkingOk = false;     // this model doesn't take the option: retry without it
                        attempt--;
                        continue;
                    }
                    if (f.code == 400 && (low.contains("api key") || low.contains("api_key"))) {
                        throw new IOException(explainGemini(f.code, shortError(f.body)));   // bad key: stop now
                    }
                    if (f.code == 401 || f.code == 403) throw new IOException(explainGemini(f.code, shortError(f.body)));
                    boolean busy = f.code == 503 || f.code == 500 || f.code == 429 || f.code == 504;
                    if (busy) {
                        if (attempt == 0 && System.currentTimeMillis() + 2000 < deadline) {
                            Thread.sleep(500);        // busy: one quick retry
                            continue;
                        }
                        geminiBadUntil.put(model, System.currentTimeMillis() + 30000);
                        break;
                    }
                    if (f.code == 404) geminiBadUntil.put(model, Long.MAX_VALUE);   // model doesn't exist: never again
                    break;                                        // other 400s (e.g. no audio support): next model, this request only
                } catch (java.net.SocketTimeoutException e) {
                    lastNet = e;
                    geminiBadUntil.put(model, System.currentTimeMillis() + 30000);
                    break;
                }
            }
        }
        if (last != null) throw new IOException(explainGemini(last.code, shortError(last.body)));
        if (lastNet != null) throw lastNet;
        throw new IOException("زمان پاسخ Gemini تمام شد؛ اینترنت را بررسی کنید");
    }

    private volatile String lastModel = "";

    public String lastModel() {
        return lastModel;
    }

    private String geminiOnce(String model, String sys, JSONArray parts, boolean json, String key) throws Exception {
        JSONObject body = new JSONObject();
        body.put("systemInstruction", new JSONObject().put("parts", textParts(sys)));
        JSONArray contents = new JSONArray();
        JSONObject c = new JSONObject();
        c.put("role", "user");
        c.put("parts", parts);
        contents.put(c);
        body.put("contents", contents);
        JSONObject gc = new JSONObject();
        if (json) gc.put("responseMimeType", "application/json");
        if (geminiThinkingOk && !model.toLowerCase().contains("gemini-2")) {
            gc.put("thinkingConfig", new JSONObject().put("thinkingLevel", "MINIMAL"));
        }
        body.put("generationConfig", gc);

        HttpURLConnection conn = (HttpURLConnection) new URL(
                "https://generativelanguage.googleapis.com/v1beta/models/" + model + ":generateContent").openConnection();
        try {
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(15000);
            conn.setDoOutput(true);
            conn.setRequestProperty("content-type", "application/json");
            conn.setRequestProperty("x-goog-api-key", key);
            OutputStream os = conn.getOutputStream();
            os.write(body.toString().getBytes(StandardCharsets.UTF_8));
            os.close();
            int code = conn.getResponseCode();
            String resp = readAll(code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream());
            if (code < 200 || code >= 300) throw new HttpFail(code, resp);
            JSONObject j = new JSONObject(resp);
            JSONArray cands = j.optJSONArray("candidates");
            if (cands == null || cands.length() == 0) {
                JSONObject fb = j.optJSONObject("promptFeedback");
                throw new IOException("پاسخی برنگشت" + (fb != null ? " (" + fb.optString("blockReason") + ")" : ""));
            }
            JSONObject content = cands.getJSONObject(0).optJSONObject("content");
            JSONArray ps = content == null ? null : content.optJSONArray("parts");
            StringBuilder out = new StringBuilder();
            if (ps != null) {
                for (int i = 0; i < ps.length(); i++) {
                    JSONObject p = ps.getJSONObject(i);
                    if (p.optBoolean("thought", false)) continue;
                    out.append(p.optString("text", ""));
                }
            }
            if (out.length() == 0) throw new IOException("پاسخ خالی از " + model);
            return out.toString();
        } finally {
            conn.disconnect();
        }
    }

    private static String explainGemini(int code, String msg) {
        String hint;
        String low = msg.toLowerCase();
        if (code == 400 && low.contains("api key")) hint = "کلید Gemini نامعتبر است؛ آن را دوباره از aistudio.google.com کپی کنید.";
        else if (code == 400 && low.contains("location")) hint = "سرویس Gemini از این منطقه در دسترس نیست.";
        else if (code == 400) hint = "درخواست رد شد؛ معمولاً نام مدل اشتباه است.";
        else if (code == 403) hint = "این کلید اجازهٔ استفاده از Gemini API را ندارد (در Google AI Studio بررسی کنید).";
        else if (code == 404) hint = "نام مدل پیدا نشد؛ در تنظیمات نام مدل را بررسی کنید.";
        else if (code == 429) hint = "سهمیهٔ رایگان یا محدودیت تعداد درخواست تمام شده؛ کمی صبر کنید.";
        else if (code >= 500) hint = "کلید شما درست است؛ سرورهای Gemini الان خیلی شلوغ‌اند (همهٔ مدل‌ها امتحان شد). چند ثانیه بعد دوباره امتحان کنید.";
        else hint = "خطای سرویس.";
        return hint + "\n(HTTP " + code + ": " + msg + ")";
    }

    private String callAnthropic(String sys, String user, String key) throws Exception {
        JSONObject body = new JSONObject();
        body.put("model", prefs.model());
        body.put("max_tokens", 1024);
        body.put("system", sys);
        JSONArray msgs = new JSONArray();
        JSONObject m = new JSONObject();
        m.put("role", "user");
        m.put("content", user);
        msgs.put(m);
        body.put("messages", msgs);

        String base = prefs.baseUrl();
        HttpURLConnection c = (HttpURLConnection) new URL(base + "/v1/messages").openConnection();
        try {
            c.setRequestMethod("POST");
            c.setConnectTimeout(8000);
            c.setReadTimeout(20000);
            c.setDoOutput(true);
            c.setRequestProperty("content-type", "application/json");
            c.setRequestProperty("x-api-key", key);
            if (!base.contains("api.anthropic.com")) {
                // Anthropic-compatible providers (z.ai/GLM, proxies) usually expect a Bearer token.
                c.setRequestProperty("Authorization", "Bearer " + key);
            }
            c.setRequestProperty("anthropic-version", "2023-06-01");
            OutputStream os = c.getOutputStream();
            os.write(body.toString().getBytes(StandardCharsets.UTF_8));
            os.close();

            int code = c.getResponseCode();
            String resp = readAll(code >= 200 && code < 300 ? c.getInputStream() : c.getErrorStream());
            if (code < 200 || code >= 300) throw new IOException(explain(code, shortError(resp)));
            JSONObject j = new JSONObject(resp);
            JSONArray content = j.getJSONArray("content");
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < content.length(); i++) {
                JSONObject b = content.getJSONObject(i);
                if ("text".equals(b.optString("type"))) out.append(b.optString("text"));
            }
            return out.toString();
        } finally {
            c.disconnect();
        }
    }

    private static String explain(int code, String msg) {
        String hint;
        if (code == 401) hint = "کلید نامعتبر است یا مال این سرویس نیست. اگر کلید GLM/z.ai دارید، دکمهٔ «GLM (z.ai)» را بزنید.";
        else if (code == 403) hint = "این کلید اجازهٔ دسترسی به این مدل را ندارد.";
        else if (code == 404) hint = "آدرس سرویس یا نام مدل اشتباه است.";
        else if (code == 400 && msg.toLowerCase().contains("credit")) hint = "اعتبار حساب API کافی نیست.";
        else if (code == 400) hint = "درخواست رد شد؛ معمولاً نام مدل اشتباه است.";
        else if (code == 429) hint = "تعداد درخواست‌ها زیاد است یا سهمیهٔ حساب تمام شده.";
        else if (code >= 500) hint = "سرور سرویس موقتاً در دسترس نیست.";
        else hint = "خطای سرویس.";
        return hint + "\n(HTTP " + code + ": " + msg + ")";
    }

    private static String shortError(String resp) {
        try {
            JSONObject j = new JSONObject(resp);
            JSONObject e = j.optJSONObject("error");
            if (e != null) return e.optString("message", resp);
        } catch (Exception ignored) {
        }
        return resp.length() > 200 ? resp.substring(0, 200) : resp;
    }

    private static String readAll(InputStream is) throws IOException {
        if (is == null) return "";
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = is.read(buf)) > 0) bo.write(buf, 0, n);
        is.close();
        return new String(bo.toByteArray(), StandardCharsets.UTF_8);
    }
}
