package com.pol.translator;

import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/** Anthropic Messages API. Results come back on the main thread. */
final class Claude {
    interface Callback {
        void onResult(String translation, String english);
        void onError(String message);
    }

    private final ExecutorService io = Executors.newFixedThreadPool(3);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final OkHttpClient http = new OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).build();

    /** @param accurate Sonnet first (more accurate); otherwise Haiku first (faster) */
    void translate(String key, boolean accurate, String system, String user, Callback cb) {
        String[] models = accurate ? new String[]{"claude-sonnet-5-5", "claude-haiku-5-5"}
                : new String[]{"claude-haiku-5-5", "claude-sonnet-5-5"};
        io.execute(() -> {
            String error = "اتصال به Claude برقرار نشد؛ اینترنت را بررسی کنید";
            for (String model : models) {
                try {
                    JSONObject body = new JSONObject().put("model", model).put("max_tokens", 1024)
                            .put("system", system)
                            .put("messages", new JSONArray().put(new JSONObject().put("role", "user").put("content", user)));
                    Request req = new Request.Builder().url("https://api.anthropic.com/v1/messages")
                            .header("x-api-key", key).header("anthropic-version", "2023-06-01")
                            .post(RequestBody.create(body.toString(), MediaType.get("application/json"))).build();
                    try (Response res = http.newCall(req).execute()) {
                        String s = res.body() == null ? "" : res.body().string();
                        if (!res.isSuccessful()) {
                            String low = s.toLowerCase();
                            if (res.code() == 401 || res.code() == 403) {
                                error = "کلید Claude پذیرفته نشد؛ آن را در تنظیمات بررسی کنید";
                                break;
                            }
                            if (low.contains("credit balance")) {
                                error = "اعتبار حساب Anthropic تمام شده است";
                                break;
                            }
                            error = res.code() == 429 ? "محدودیت درخواست Claude؛ چند ثانیه صبر کنید" : "خطای Claude (" + res.code() + ")";
                            continue;                  // overloaded / model unavailable: try the other model
                        }
                        JSONArray c = new JSONObject(s).getJSONArray("content");
                        StringBuilder out = new StringBuilder();
                        for (int i = 0; i < c.length(); i++) out.append(c.getJSONObject(i).optString("text"));
                        String[] r = parse(out.toString());
                        if (r[0].isEmpty()) continue;
                        main.post(() -> cb.onResult(r[0], r[1]));
                        return;
                    }
                } catch (Exception e) {
                    // network problem: try once more with the other model
                }
            }
            String m = error;
            main.post(() -> cb.onError(m));
        });
    }

    /** {translation, english}; plain text is taken as the translation. */
    static String[] parse(String r) {
        r = r.trim();
        if (r.startsWith("```")) r = r.replaceAll("^```[a-zA-Z]*", "").replaceAll("```$", "").trim();
        int a = r.indexOf('{'), b = r.lastIndexOf('}');
        if (a >= 0 && b > a) {
            try {
                JSONObject j = new JSONObject(r.substring(a, b + 1));
                return new String[]{j.optString("translation").trim(), j.optString("english").trim()};
            } catch (Exception ignored) {
                // fall through
            }
        }
        return new String[]{r, ""};
    }

    void close() {
        io.shutdown();
    }
}
