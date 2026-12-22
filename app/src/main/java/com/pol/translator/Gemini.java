package com.pol.translator;

import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okio.BufferedSource;

/**
 * Gemini with a free key. Flash-Lite answers at once and has by far the largest free allowance;
 * when it is used up or fails, the next model and then the keyless translator take over.
 */
final class Gemini implements Conversation.Translator {

    interface Access {
        String geminiKey();
    }

    static String base = "https://generativelanguage.googleapis.com";
    private static final String[] MODELS = {"gemini-3.5-flash-lite", "gemini-3.1-flash-lite"};

    private final Access access;
    private final Conversation.Translator fallback;
    private final PhoneTranslator.Status status;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final OkHttpClient http = new OkHttpClient.Builder().connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS).callTimeout(15, TimeUnit.SECONDS).build();

    Gemini(Access access, Conversation.Translator fallback, PhoneTranslator.Status status) {
        this.access = access;
        this.fallback = fallback;
        this.status = status;
    }

    /** Opens the connection early, so the first sentence doesn't wait for it. */
    void warmUp() {
        http.newCall(new Request.Builder().url(base + "/").head().build()).enqueue(new okhttp3.Callback() {
            @Override
            public void onFailure(Call call, IOException e) { }

            @Override
            public void onResponse(Call call, Response r) {
                r.close();
            }
        });
    }

    @Override
    public Runnable translate(boolean fromPersian, String text, String system, String user, Callback cb) {
        Job j = new Job(fromPersian, text, system, user, cb);
        j.send(0);
        return j::cancel;
    }

    private final class Job implements okhttp3.Callback {
        final boolean fromPersian;
        final String text, system, user;
        final Callback cb;
        volatile boolean over;
        private volatile Call call;
        private Runnable cancelFallback;
        private int model;

        Job(boolean fromPersian, String text, String system, String user, Callback cb) {
            this.fromPersian = fromPersian;
            this.text = text;
            this.system = system;
            this.user = user;
            this.cb = cb;
        }

        void cancel() {
            over = true;
            Call c = call;
            if (c != null) c.cancel();
            if (cancelFallback != null) cancelFallback.run();
        }

        void send(int which) {
            model = which;
            try {
                JSONObject body = new JSONObject()
                        .put("systemInstruction", new JSONObject().put("parts", part(system)))
                        .put("contents", new JSONArray().put(new JSONObject().put("role", "user").put("parts", part(user))))
                        .put("generationConfig", new JSONObject()
                                .put("thinkingConfig", new JSONObject().put("thinkingLevel", "minimal")));
                call = http.newCall(new Request.Builder()
                        .url(base + "/v1beta/models/" + MODELS[which] + ":streamGenerateContent?alt=sse")
                        .header("x-goog-api-key", access.geminiKey())
                        .post(RequestBody.create(body.toString(), MediaType.get("application/json"))).build());
                call.enqueue(this);
            } catch (Exception e) {                    // e.g. a key with characters a header can't carry
                main.post(() -> give("کلید Gemini درست نیست؛ آن را در تنظیمات بررسی کنید"));
            }
        }

        private JSONArray part(String s) throws Exception {
            return new JSONArray().put(new JSONObject().put("text", s));
        }

        /** The next model, or the keyless translator. */
        private void next(String why) {
            main.post(() -> {
                if (over) return;
                if (model + 1 < MODELS.length) send(model + 1);
                else give(why);
            });
        }

        private void give(String why) {
            if (over) return;
            status.onStatus(why + " — فعلاً با مترجم رایگان بدون کلید");
            cancelFallback = fallback.translate(fromPersian, text, system, user, cb);
        }

        @Override
        public void onFailure(Call c, IOException e) {
            if (!over) next("Gemini پاسخ نداد");
        }

        @Override
        public void onResponse(Call c, Response res) {
            StringBuilder all = new StringBuilder();
            boolean translated = false;
            try (Response r = res) {
                if (!r.isSuccessful()) {
                    String body = r.body() == null ? "" : r.body().string().toLowerCase(java.util.Locale.ROOT);
                    if (r.code() == 401 || r.code() == 403 || body.contains("api key") || body.contains("api_key")) {
                        main.post(() -> give("کلید Gemini پذیرفته نشد"));
                    } else {
                        next(r.code() == 429 ? "سهمیهٔ Gemini فعلاً پر است" : "خطای Gemini (" + r.code() + ")");
                    }
                    return;
                }
                BufferedSource in = r.body().source();
                String line;
                while (!over && (line = in.readUtf8Line()) != null) {
                    if (!line.startsWith("data:")) continue;
                    JSONArray cs = new JSONObject(line.substring(5).trim()).optJSONArray("candidates");
                    JSONObject content = cs == null || cs.length() == 0 ? null : cs.getJSONObject(0).optJSONObject("content");
                    JSONArray ps = content == null ? null : content.optJSONArray("parts");
                    for (int i = 0; ps != null && i < ps.length(); i++) {
                        if (!ps.getJSONObject(i).optBoolean("thought")) all.append(ps.getJSONObject(i).optString("text"));
                    }
                    if (translated) continue;
                    String t = Reply.done(all, "t");
                    if (t != null) {
                        translated = true;
                        ready(Reply.status(all), t);
                    } else {
                        String soFar = Reply.soFar(all, "t");
                        if (!soFar.isEmpty()) main.post(() -> {
                            if (!over) cb.onProgress(soFar);
                        });
                    }
                }
            } catch (Exception e) {
                if (!translated) {
                    if (!over) next("ارتباط با Gemini قطع شد");
                    return;
                }
            }
            if (over) return;
            if (!translated) {
                String t = Reply.translation(all);
                if (t.isEmpty()) {
                    next("Gemini ترجمه‌ای نداد");
                    return;
                }
                ready(Reply.status(all), t);
            }
            String en = Reply.done(all, "en"), src = Reply.done(all, "src");
            main.post(() -> {
                if (!over) cb.onDetails(en == null ? "" : en, src == null ? "" : src);
            });
        }

        private void ready(int s, String t) {
            int st = s == Reply.OK && t.isEmpty() ? Reply.UNCLEAR : s;
            main.post(() -> {
                if (over) return;
                status.onStatus("");
                cb.onTranslation(st, t);
            });
        }
    }
}
