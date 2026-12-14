package com.pol.translator;

import android.os.Handler;
import android.os.Looper;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/** Gemini requests: accurate re-translation of a finished turn, speech for it, and typed translation. */
final class TextAi {
    interface Callback {
        void onResult(String text);
        void onError(String message);
    }

    interface Refined {
        void onResult(String source, String translation, String english);
        void onError(String message);
    }

    interface Speech {
        void onResult(byte[] pcm);
        void onError(String message);
    }

    private interface Body {
        JSONObject make(boolean thinking) throws Exception;
    }

    private static final class HttpFail extends IOException {
        final int code;
        final String body;

        HttpFail(int code, String body) {
            super("HTTP " + code);
            this.code = code;
            this.body = body == null ? "" : body;
        }
    }

    private static final String BASE = "https://generativelanguage.googleapis.com/v1beta/";
    private static final List<String> TEXT_FALLBACK = Arrays.asList("gemini-3.5-flash", "gemini-flash-latest");
    private static final List<String> TTS_FALLBACK = Arrays.asList("gemini-3.1-flash-tts-preview", "gemini-2.5-flash-preview-tts");

    private final ExecutorService io = Executors.newFixedThreadPool(3);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final OkHttpClient http = new OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).build();
    private volatile List<String> textModels = TEXT_FALLBACK, ttsModels = TTS_FALLBACK;
    private volatile String listedFor = "";
    private volatile boolean thinking = true;

    /** Learns which models this key can use (once per key, in the background). */
    void prepare(String key) {
        if (!key.isEmpty()) io.execute(() -> pick(key));
    }

    private synchronized void pick(String key) {
        if (key.equals(listedFor)) return;
        List<String> names = new ArrayList<>();
        try (Response r = http.newCall(new Request.Builder().url(BASE + "models?pageSize=1000")
                .header("x-goog-api-key", key).build()).execute()) {
            if (!r.isSuccessful()) return;
            JSONArray a = new JSONObject(r.body().string()).optJSONArray("models");
            for (int i = 0; a != null && i < a.length(); i++) {
                JSONObject m = a.getJSONObject(i);
                JSONArray g = m.optJSONArray("supportedGenerationMethods");
                if (g != null && g.toString().contains("\"generateContent\"")) names.add(m.optString("name").replace("models/", ""));
            }
        } catch (Exception e) {
            return;
        }
        List<String> t = Models.rank(names, false), s = Models.rank(names, true);
        textModels = t.isEmpty() ? TEXT_FALLBACK : t.subList(0, Math.min(3, t.size()));
        ttsModels = s.isEmpty() ? TTS_FALLBACK : s.subList(0, Math.min(2, s.size()));
        listedFor = key;
    }

    void ask(String key, String instruction, String text, Callback cb) {
        io.execute(() -> {
            try {
                pick(key);
                String r = textOf(generate(key, textModels, think -> config(new JSONObject()
                        .put("systemInstruction", parts(instruction))
                        .put("contents", new JSONArray().put(parts(text).put("role", "user"))), think, false)));
                main.post(() -> cb.onResult(r.trim()));
            } catch (Exception e) {
                String m = message(e);
                main.post(() -> cb.onError(m));
            }
        });
    }

    /**
     * Listens to the whole finished utterance again and translates it carefully, with the
     * conversation so far as context. The live draft is given as a hint only.
     */
    void refine(String key, byte[] wav, String from, String to, String register, String draftSource,
                String draftTranslation, String context, Refined cb) {
        io.execute(() -> {
            try {
                pick(key);
                String sys = "You are an expert professional interpreter between Korean and Persian (Farsi), "
                        + "used in real conversations between a Persian speaker and a Korean speaker in Korea. "
                        + "You receive the recording of one speaker who spoke " + from + ". "
                        + "1) Listen carefully and write exactly what was said in " + from + ", in its native script "
                        + "(Hangul for Korean, Persian script for Persian), with correct spelling and punctuation. "
                        + "Ignore other voices, noise and speech in any other language. "
                        + "2) Translate it into " + to + " so that the listener understands exactly what was meant: "
                        + "faithful to the meaning and intent, natural as a native speaker would say it, never word-for-word. "
                        + "Keep names, numbers, dates, prices, addresses and units exactly. Do not add or omit information. "
                        + register + " "
                        + "3) Translate it into clear English (used only to double-check). "
                        + "A fast live system produced the draft below; it often mishears words and mistranslates, so "
                        + "trust the audio, and use the draft only as a hint. Use the conversation context to resolve "
                        + "ambiguous words. If the audio has no intelligible speech, correct the draft instead. "
                        + "Respond only with JSON: {\"source\": \"...\", \"translation\": \"...\", \"english\": \"...\"}.";
                String hint = context + "Draft transcript (" + from + "): " + draftSource
                        + "\nDraft translation (" + to + "): " + draftTranslation;
                JSONObject audio = new JSONObject().put("inlineData", new JSONObject()
                        .put("mimeType", "audio/wav").put("data", Base64.encodeToString(wav, Base64.NO_WRAP)));
                JSONObject user = new JSONObject().put("role", "user").put("parts", new JSONArray()
                        .put(audio).put(new JSONObject().put("text", hint)));
                String r = textOf(generate(key, textModels, think -> config(new JSONObject()
                        .put("systemInstruction", parts(sys))
                        .put("contents", new JSONArray().put(user)), think, true))).trim();
                if (r.startsWith("```")) r = r.replaceAll("^```[a-zA-Z]*", "").replaceAll("```$", "").trim();
                int a = r.indexOf('{'), b = r.lastIndexOf('}');
                JSONObject j = new JSONObject(a >= 0 && b > a ? r.substring(a, b + 1) : r);
                String src = j.optString("source").trim(), tr = j.optString("translation").trim(), en = j.optString("english").trim();
                if (tr.isEmpty()) throw new IOException("empty");
                main.post(() -> cb.onResult(src, tr, en));
            } catch (Exception e) {
                String m = message(e);
                main.post(() -> cb.onError(m));
            }
        });
    }

    /** Reads the accurate translation aloud (24 kHz PCM). */
    void speak(String key, String text, Speech cb) {
        io.execute(() -> {
            try {
                pick(key);
                JSONObject r = generate(key, ttsModels, think -> new JSONObject()
                        .put("contents", new JSONArray().put(parts(text).put("role", "user")))
                        .put("generationConfig", new JSONObject()
                                .put("responseModalities", new JSONArray().put("AUDIO"))
                                .put("speechConfig", new JSONObject().put("voiceConfig", new JSONObject()
                                        .put("prebuiltVoiceConfig", new JSONObject().put("voiceName", "Kore"))))));
                ByteArrayOutputStream pcm = new ByteArrayOutputStream();
                JSONArray p = r.getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts");
                for (int i = 0; i < p.length(); i++) {
                    JSONObject d = p.getJSONObject(i).optJSONObject("inlineData");
                    if (d != null) pcm.write(Base64.decode(d.optString("data"), Base64.DEFAULT));
                }
                if (pcm.size() < 4800) throw new IOException("no audio");
                byte[] out = pcm.toByteArray();
                main.post(() -> cb.onResult(out));
            } catch (Exception e) {
                String m = message(e);
                main.post(() -> cb.onError(m));
            }
        });
    }

    /** Claude (optional, only with the user's own key): translation of an already-transcribed utterance. */
    void claude(String key, String system, String text, Callback cb) {
        io.execute(() -> {
            String error = "خطای Claude";
            for (String model : new String[]{"claude-sonnet-5-5", "claude-haiku-5-5"}) {
                try {
                    JSONObject body = new JSONObject().put("model", model).put("max_tokens", 1500)
                            .put("temperature", 0.2).put("system", system)
                            .put("messages", new JSONArray().put(new JSONObject().put("role", "user").put("content", text)));
                    Request req = new Request.Builder().url("https://api.anthropic.com/v1/messages")
                            .header("x-api-key", key).header("anthropic-version", "2023-06-01")
                            .post(RequestBody.create(body.toString(), MediaType.get("application/json"))).build();
                    try (Response res = http.newCall(req).execute()) {
                        String s = res.body() == null ? "" : res.body().string();
                        if (res.code() == 401 || res.code() == 403) {
                            error = "کلید Claude پذیرفته نشد";
                            break;
                        }
                        if (!res.isSuccessful()) {
                            error = "خطای Claude (" + res.code() + ")";
                            continue;
                        }
                        JSONArray c = new JSONObject(s).getJSONArray("content");
                        StringBuilder out = new StringBuilder();
                        for (int i = 0; i < c.length(); i++) out.append(c.getJSONObject(i).optString("text"));
                        String r = out.toString().trim();
                        if (r.isEmpty()) continue;
                        main.post(() -> cb.onResult(r));
                        return;
                    }
                } catch (Exception e) {
                    error = "اتصال به Claude برقرار نشد";
                }
            }
            String m = error;
            main.post(() -> cb.onError(m));
        });
    }

    /** Pulls {"translation","english"} out of a model's JSON answer. */
    static String[] translationJson(String r) {
        try {
            r = r.trim();
            int a = r.indexOf('{'), b = r.lastIndexOf('}');
            JSONObject j = new JSONObject(a >= 0 && b > a ? r.substring(a, b + 1) : r);
            String t = j.optString("translation").trim();
            return t.isEmpty() ? null : new String[]{t, j.optString("english").trim()};
        } catch (Exception e) {
            return null;
        }
    }

    private JSONObject config(JSONObject body, boolean think, boolean json) throws Exception {
        JSONObject g = new JSONObject().put("temperature", 0.2);
        if (json) g.put("responseMimeType", "application/json");
        if (think) g.put("thinkingConfig", new JSONObject().put("thinkingLevel", "low"));   // fast but careful
        return body.put("generationConfig", g);
    }

    private JSONObject generate(String key, List<String> models, Body body) throws Exception {
        Exception last = new IOException("no model");
        for (String model : models) {
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    return post(key, model, body.make(thinking));
                } catch (HttpFail f) {
                    last = f;
                    String low = f.body.toLowerCase();
                    if (f.code == 400 && thinking && low.contains("think")) {
                        thinking = false;                 // this model has no thinking level: ask without it
                        continue;
                    }
                    if (f.code == 401 || f.code == 403 || low.contains("api key")) throw f;
                    if ((f.code == 429 || f.code >= 500) && attempt == 0) {
                        Thread.sleep(400);
                        continue;
                    }
                    break;                                // try the next model
                } catch (IOException e) {
                    last = e;
                    break;
                }
            }
        }
        throw last;
    }

    private JSONObject post(String key, String model, JSONObject body) throws Exception {
        Request req = new Request.Builder().url(BASE + "models/" + model + ":generateContent")
                .header("x-goog-api-key", key)
                .post(RequestBody.create(body.toString(), MediaType.get("application/json"))).build();
        try (Response res = http.newCall(req).execute()) {
            String s = res.body() == null ? "" : res.body().string();
            if (!res.isSuccessful()) throw new HttpFail(res.code(), s);
            return new JSONObject(s);
        }
    }

    private static String textOf(JSONObject r) throws Exception {
        JSONArray p = r.getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts");
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < p.length(); i++) {
            JSONObject part = p.getJSONObject(i);
            if (!part.optBoolean("thought")) out.append(part.optString("text"));
        }
        return out.toString();
    }

    private static JSONObject parts(String text) throws Exception {
        return new JSONObject().put("parts", new JSONArray().put(new JSONObject().put("text", text)));
    }

    private static String message(Exception e) {
        if (e instanceof HttpFail) {
            int c = ((HttpFail) e).code;
            if (c == 401 || c == 403 || ((HttpFail) e).body.toLowerCase().contains("api key")) return "کلید Gemini پذیرفته نشد";
            if (c == 429) return "سهمیهٔ Gemini موقتاً پر است";
            return "خطای Gemini (" + c + ")";
        }
        return "اتصال برقرار نشد؛ اینترنت را بررسی کنید";
    }

    void close() {
        io.shutdown();
    }
}
