package com.pol.translator;

import android.os.Handler;
import android.os.Looper;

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
        void onResult(String text, boolean fromLlm);
        void onError(String message);
    }

    public interface ModelCallback {
        void onStatus(String status, boolean ready);
    }

    private final Prefs prefs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newFixedThreadPool(2);
    private final Translator koToFa;
    private final Translator faToKo;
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
                        })
                        .addOnFailureListener(e -> cb.onStatus("دانلود مدل فارسی→کره‌ای ناموفق بود؛ اینترنت را بررسی کنید", false)))
                .addOnFailureListener(e -> cb.onStatus("دانلود مدل کره‌ای→فارسی ناموفق بود؛ اینترنت را بررسی کنید", false));
    }

    /** Fast on-device translation. */
    public void translateQuick(String text, Lang from, final Callback cb) {
        if (text == null || text.trim().isEmpty()) return;
        Translator t = from == Lang.KO ? koToFa : faToKo;
        t.translate(text)
                .addOnSuccessListener(r -> cb.onResult(r, false))
                .addOnFailureListener(e -> cb.onError(modelsReady
                        ? "خطای ترجمهٔ آفلاین: " + e.getMessage()
                        : "مدل‌های آفلاین هنوز آماده نیستند"));
    }

    /** Best-quality translation for a finished sentence. */
    public void translateFinal(final String text, final Lang from, boolean force, final Callback cb) {
        final String key = prefs.apiKey();
        boolean useLlm = !key.isEmpty() && (force || prefs.mode() != Prefs.MODE_FAST);
        if (!useLlm) {
            translateQuick(text, from, cb);
            return;
        }
        io.execute(() -> {
            try {
                final String r = callClaude(text, from, key);
                main.post(() -> cb.onResult(r, true));
            } catch (Exception e) {
                main.post(() -> translateQuick(text, from, cb));
            }
        });
    }

    /** Checks the API key with a short request. */
    public void testKey(final Callback cb) {
        final String key = prefs.apiKey();
        if (key.isEmpty()) {
            cb.onError("کلیدی وارد نشده است");
            return;
        }
        io.execute(() -> {
            try {
                final String r = callClaude("안녕하세요, 만나서 반갑습니다.", Lang.KO, key);
                main.post(() -> cb.onResult(r, true));
            } catch (Exception e) {
                String m = e.getMessage();
                if (e instanceof java.net.UnknownHostException) m = "به سرور وصل نشد؛ اینترنت یا آدرس سرویس را بررسی کنید";
                else if (e instanceof java.net.SocketTimeoutException) m = "سرور جواب نداد (زمان تمام شد)";
                else if (m == null) m = e.getClass().getSimpleName();
                final String fm = m;
                main.post(() -> cb.onError(fm));
            }
        });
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
        io.shutdown();
    }

    private String callClaude(String text, Lang from, String key) throws Exception {
        Lang to = from.other();
        StringBuilder sys = new StringBuilder();
        sys.append("You are an expert live interpreter between Korean and Persian (Farsi). ")
                .append("Translate the speaker's utterance from ").append(from.english)
                .append(" into ").append(to.english).append(". ")
                .append("Output ONLY the translation: no quotes, notes, romanization or explanations. ")
                .append("Preserve meaning, tone, names, numbers, dates and units exactly. ")
                .append("The input comes from speech recognition and may contain recognition errors or missing punctuation; ")
                .append("infer the most likely intended meaning, using the conversation context if given. ");
        if (to == Lang.KO) {
            sys.append(prefs.formal()
                    ? "Use natural polite Korean (존댓말, -요/-습니다 endings). "
                    : "Use natural casual Korean (반말). ");
        } else {
            sys.append("Write natural, polite, everyday Persian in Persian script, as an Iranian native speaker would say it. ");
        }

        StringBuilder user = new StringBuilder();
        if (prefs.mode() == Prefs.MODE_ACCURATE) {
            synchronized (history) {
                if (!history.isEmpty()) {
                    user.append("Earlier in this conversation (context only, do not translate):\n");
                    for (String[] h : history) user.append(h[0]).append(": ").append(h[1]).append('\n');
                    user.append("\nTranslate this new utterance:\n");
                }
            }
        }
        user.append(text);

        JSONObject body = new JSONObject();
        body.put("model", prefs.model());
        body.put("max_tokens", 1024);
        body.put("system", sys.toString());
        JSONArray msgs = new JSONArray();
        JSONObject m = new JSONObject();
        m.put("role", "user");
        m.put("content", user.toString());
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
            byte[] data = body.toString().getBytes(StandardCharsets.UTF_8);
            OutputStream os = c.getOutputStream();
            os.write(data);
            os.close();

            int code = c.getResponseCode();
            String resp = readAll(code >= 200 && code < 300 ? c.getInputStream() : c.getErrorStream());
            if (code < 200 || code >= 300) {
                throw new IOException(explain(code, shortError(resp)));
            }
            JSONObject j = new JSONObject(resp);
            JSONArray content = j.getJSONArray("content");
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < content.length(); i++) {
                JSONObject b = content.getJSONObject(i);
                if ("text".equals(b.optString("type"))) out.append(b.optString("text"));
            }
            String r = out.toString().trim();
            if (r.isEmpty()) throw new IOException("empty response");
            return r;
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
