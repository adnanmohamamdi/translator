package com.pol.translator;

import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/** Text requests: typed translation and the English check line. */
final class TextAi {
    interface Callback {
        void onResult(String text);
        void onError(String message);
    }

    private static final String[] MODELS = {"gemini-flash-latest", "gemini-3.5-flash"};
    private final ExecutorService io = Executors.newFixedThreadPool(2);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final OkHttpClient http = new OkHttpClient.Builder()
            .callTimeout(20, java.util.concurrent.TimeUnit.SECONDS).build();

    void ask(String key, String instruction, String text, Callback cb) {
        io.execute(() -> {
            String error = "اتصال برقرار نشد؛ اینترنت را بررسی کنید";
            for (String model : MODELS) {
                try {
                    JSONObject body = new JSONObject()
                            .put("systemInstruction", parts(instruction))
                            .put("contents", new JSONArray().put(parts(text)));
                    Request req = new Request.Builder()
                            .url("https://generativelanguage.googleapis.com/v1beta/models/" + model + ":generateContent")
                            .header("x-goog-api-key", key)
                            .post(RequestBody.create(body.toString(), MediaType.get("application/json")))
                            .build();
                    try (Response res = http.newCall(req).execute()) {
                        if (!res.isSuccessful()) {
                            error = "خطای Gemini (" + res.code() + ")";
                            continue;
                        }
                        JSONArray p = new JSONObject(res.body().string()).getJSONArray("candidates")
                                .getJSONObject(0).getJSONObject("content").getJSONArray("parts");
                        StringBuilder out = new StringBuilder();
                        for (int i = 0; i < p.length(); i++) out.append(p.getJSONObject(i).optString("text"));
                        String result = out.toString().trim();
                        if (result.isEmpty()) continue;
                        main.post(() -> cb.onResult(result));
                        return;
                    }
                } catch (Exception ignored) {
                    // try the next model
                }
            }
            final String message = error;
            main.post(() -> cb.onError(message));
        });
    }

    private static JSONObject parts(String text) throws Exception {
        return new JSONObject().put("parts", new JSONArray().put(new JSONObject().put("text", text)));
    }

    void close() {
        io.shutdown();
    }
}
