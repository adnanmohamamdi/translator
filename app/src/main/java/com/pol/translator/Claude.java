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
 * Anthropic Messages API, streamed: the translation is used the moment it is complete,
 * without waiting for the check line after it. Callbacks arrive on the main thread.
 */
final class Claude implements Conversation.Translator {

    static final int FAST = 0, BALANCED = 1, BEST = 2;
    static final String[] NAMES = {"سریع و ارزان (Haiku)", "دقیق (Sonnet)", "حداکثر دقت، گران‌تر (Opus)"};
    private static final String HAIKU = "claude-haiku-5-5";
    private static final String[] MODELS = {HAIKU, "claude-sonnet-5-6", "claude-opus-5-6"};

    static String base = "https://api.anthropic.com";

    interface Access {
        String claudeKey();
        int quality();
    }

    private final Access access;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final OkHttpClient http = new OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS).build();

    Claude(Access access) {
        this.access = access;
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
    public Runnable translate(boolean fromPersian, String text, String system, String user, Conversation.Translator.Callback cb) {
        Job j = new Job(access.claudeKey(), system, user, cb);
        if (j.key.isEmpty()) main.post(() -> j.fail("کلید Claude در تنظیمات وارد نشده است"));
        else j.send(MODELS[access.quality()]);
        return j::cancel;
    }

    private final class Job implements okhttp3.Callback {
        final String key, system, user;
        final Conversation.Translator.Callback cb;
        volatile boolean over;
        private volatile Call call;
        private String model;
        private int tries;

        Job(String key, String system, String user, Conversation.Translator.Callback cb) {
            this.key = key;
            this.system = system;
            this.user = user;
            this.cb = cb;
        }

        void cancel() {
            over = true;
            Call c = call;
            if (c != null) c.cancel();
        }

        void fail(String message) {
            if (over) return;
            over = true;
            cb.onError(message);
        }

        void send(String useModel) {
            if (over) return;
            model = useModel;
            tries++;
            try {
                JSONObject body = new JSONObject().put("model", model).put("max_tokens", 4000).put("stream", true)
                        .put("system", system)
                        .put("messages", new JSONArray().put(new JSONObject().put("role", "user").put("content", user)));
                // These models think before answering by default, which costs seconds here.
                if (model.equals(HAIKU)) body.put("thinking", new JSONObject().put("type", "disabled"));
                else body.put("output_config", new JSONObject().put("effort", "low"));
                call = http.newCall(new Request.Builder().url(base + "/v1/messages")
                        .header("x-api-key", key).header("anthropic-version", "2023-06-01")
                        .post(RequestBody.create(body.toString(), MediaType.get("application/json"))).build());
                call.enqueue(this);
            } catch (Exception e) {                     // e.g. a key with characters a header can't carry
                main.post(() -> fail("کلید Claude درست نیست؛ دوباره آن را کپی کنید"));
            }
        }

        /** Tries again: first the same model, then the fast one. */
        private void again(String message) {
            main.post(() -> {
                if (over) return;
                if (tries >= 3) fail(message);
                else main.postDelayed(() -> send(tries == 1 ? model : HAIKU), 400L * tries);
            });
        }

        @Override
        public void onFailure(Call c, IOException e) {
            if (!over) again("اتصال به Claude برقرار نشد؛ اینترنت را بررسی کنید");
        }

        @Override
        public void onResponse(Call c, Response res) {
            StringBuilder all = new StringBuilder();
            boolean translated = false;
            String problem = "";
            try (Response r = res) {
                if (!r.isSuccessful()) {
                    refused(r.code(), r.body() == null ? "" : r.body().string());
                    return;
                }
                BufferedSource in = r.body().source();
                String line;
                while (!over && (line = in.readUtf8Line()) != null) {
                    if (!line.startsWith("data:")) continue;
                    JSONObject e = new JSONObject(line.substring(5).trim());
                    String type = e.optString("type");
                    if (type.equals("message_stop")) break;
                    if (type.equals("error")) {
                        problem = "Claude الان شلوغ است؛ دوباره بزنید";
                        break;
                    }
                    JSONObject d = e.optJSONObject("delta");
                    if (!type.equals("content_block_delta") || d == null || !d.optString("type").equals("text_delta")) continue;
                    all.append(d.optString("text"));
                    if (translated) continue;
                    String t = Reply.done(all, "t");
                    if (t != null) {
                        translated = true;
                        give(Reply.status(all), t);
                    } else {
                        String part = Reply.soFar(all, "t");
                        if (!part.isEmpty()) main.post(() -> {
                            if (!over) cb.onProgress(part);
                        });
                    }
                }
            } catch (Exception e) {
                problem = "ارتباط با Claude قطع شد؛ اینترنت را بررسی کنید";
            }
            if (over) return;
            if (!translated) {
                String t = problem.isEmpty() ? Reply.translation(all) : "";
                if (t.isEmpty()) {
                    again(problem.isEmpty() ? "Claude ترجمه‌ای نداد؛ دوباره بزنید" : problem);
                    return;
                }
                give(Reply.status(all), t);
            }
            String en = Reply.done(all, "en"), src = Reply.done(all, "src");
            main.post(() -> {
                if (over) return;
                over = true;
                cb.onDetails(en == null ? "" : en, src == null ? "" : src);
            });
        }

        private void give(int status, String t) {
            int s = status == Reply.OK && t.isEmpty() ? Reply.UNCLEAR : status;
            main.post(() -> {
                if (!over) cb.onTranslation(s, t);
            });
        }

        private void refused(int code, String body) {
            String low = body.toLowerCase(java.util.Locale.ROOT);
            if (code == 401) {
                main.post(() -> fail("کلید Claude پذیرفته نشد؛ آن را در تنظیمات بررسی کنید"));
            } else if (low.contains("credit balance")) {
                main.post(() -> fail("اعتبار حساب API تمام شده است؛ در console.anthropic.com شارژ کنید"));
            } else if (code == 403) {
                main.post(() -> fail("Claude این درخواست را نپذیرفت (403)؛ کلید یا VPN را بررسی کنید"));
            } else {
                if (code == 400 || code == 404) tries = Math.max(tries, 2);     // the same request would fail again
                again(code == 429 ? "تعداد درخواست‌ها زیاد شد؛ چند ثانیه صبر کنید" : "خطای Claude (" + code + ")");
            }
        }
    }
}
