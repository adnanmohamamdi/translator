package com.pol.translator;

import android.os.Handler;
import android.os.Looper;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;

/**
 * One Gemini Live Translate WebSocket (one target language).
 * Audio recorded before the server is ready is kept, so first words are not lost.
 * Events are delivered on the main thread.
 */
final class LiveSession {

    interface Listener {
        void onSource(int ch, String text);
        void onTranslation(int ch, String text);
        void onAudio(int ch, byte[] pcm);
        void onReady(int ch);
        void onFatal(String message);
    }

    private static final String URL = "https://generativelanguage.googleapis.com/ws/"
            + "google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent";
    private static final String[] MODELS = {"gemini-4-live-translate", "gemini-3.5-live-translate-preview"};
    private static final int MAX_QUEUE = 150;          // 15 s of 100 ms chunks

    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
            .pingInterval(20, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .build();

    private final int ch;
    private final String key, instruction;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ArrayDeque<String> queue = new ArrayDeque<>();
    private WebSocket ws;
    private boolean ready, closed;
    private int model, retries;
    private boolean useInstruction = true;

    LiveSession(int ch, String key, String instruction, Listener listener) {
        this.ch = ch;
        this.key = key;
        this.instruction = instruction;
        this.listener = listener;
        open();
    }

    private synchronized void open() {
        if (closed) return;
        ready = false;
        Request req = new Request.Builder().url(URL).header("x-goog-api-key", key).build();
        ws = HTTP.newWebSocket(req, new WebSocketListener() {
            @Override
            public void onOpen(WebSocket s, Response response) {
                s.send(setup());
            }

            @Override
            public void onMessage(WebSocket s, String text) {
                handle(s, text);
            }

            @Override
            public void onMessage(WebSocket s, ByteString bytes) {
                handle(s, bytes.utf8());
            }

            @Override
            public void onClosing(WebSocket s, int code, String reason) {
                s.close(1000, null);
                dropped(s, code, reason);
            }

            @Override
            public void onFailure(WebSocket s, Throwable t, Response response) {
                dropped(s, response == null ? 0 : response.code(), String.valueOf(t.getMessage()));
            }
        });
    }

    private String setup() {
        try {
            JSONObject translation = new JSONObject()
                    .put("targetLanguageCode", ch == Turns.FA ? "fa" : "ko")
                    .put("echoTargetLanguage", false);
            JSONObject setup = new JSONObject()
                    .put("model", "models/" + MODELS[model])
                    .put("inputAudioTranscription", new JSONObject())
                    .put("outputAudioTranscription", new JSONObject())
                    .put("generationConfig", new JSONObject()
                            .put("responseModalities", new JSONArray().put("AUDIO"))
                            .put("translationConfig", translation));
            if (useInstruction) {
                setup.put("systemInstruction", new JSONObject()
                        .put("parts", new JSONArray().put(new JSONObject().put("text", instruction))));
            }
            return new JSONObject().put("setup", setup).toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private synchronized void handle(WebSocket s, String text) {
        if (closed || s != ws) return;
        try {
            JSONObject m = new JSONObject(text);
            if (m.has("setupComplete")) {
                ready = true;
                retries = 0;
                while (!queue.isEmpty()) s.send(queue.poll());
                main.post(() -> listener.onReady(ch));
                return;
            }
            if (m.has("goAway")) {              // the server is about to disconnect: reconnect now
                ws = null;
                s.close(1000, null);
                open();
                return;
            }
            JSONObject c = m.optJSONObject("serverContent");
            if (c == null) return;
            JSONObject in = c.optJSONObject("inputTranscription");
            if (in != null) {
                String t = in.optString("text");
                if (!t.isEmpty()) main.post(() -> listener.onSource(ch, t));
            }
            JSONObject out = c.optJSONObject("outputTranscription");
            if (out != null) {
                String t = out.optString("text");
                if (!t.isEmpty()) main.post(() -> listener.onTranslation(ch, t));
            }
            JSONObject turn = c.optJSONObject("modelTurn");
            JSONArray parts = turn == null ? null : turn.optJSONArray("parts");
            for (int i = 0; parts != null && i < parts.length(); i++) {
                JSONObject d = parts.getJSONObject(i).optJSONObject("inlineData");
                if (d == null) continue;
                byte[] pcm = Base64.decode(d.optString("data"), Base64.DEFAULT);
                main.post(() -> listener.onAudio(ch, pcm));
            }
        } catch (Exception ignored) {
            // a message we don't understand: skip it
        }
    }

    private synchronized void dropped(WebSocket s, int code, String reason) {
        if (closed || s != ws) return;
        ws = null;
        boolean wasReady = ready;
        ready = false;
        String r = reason == null ? "" : reason.toLowerCase();
        if (code == 401 || code == 403 || r.contains("api key") || r.contains("api_key")) {
            fatal("کلید Gemini پذیرفته نشد. کلید را در تنظیمات بررسی کنید.");
        } else if (!wasReady && useInstruction && (r.contains("instruction") || code == 1007)) {
            useInstruction = false;                 // this model takes no tone instruction
            open();
        } else if (!wasReady && model + 1 < MODELS.length && (code == 1008 || r.contains("not found") || r.contains("not supported"))) {
            model++;
            useInstruction = true;
            open();
        } else if (r.contains("quota") || r.contains("exhausted")) {
            fatal("سهمیهٔ Gemini تمام شده است. کمی بعد دوباره امتحان کنید.");
        } else if (++retries <= 4) {
            main.postDelayed(this::open, 600L * retries);
        } else {
            fatal("اتصال به Gemini برقرار نشد (" + code + " " + reason + "). اینترنت یا VPN را بررسی کنید.");
        }
    }

    private void fatal(String message) {
        closed = true;
        main.post(() -> listener.onFatal(message));
    }

    synchronized void send(byte[] pcm, int n) {
        if (closed) return;
        String msg = "{\"realtimeInput\":{\"audio\":{\"mimeType\":\"audio/pcm;rate=16000\",\"data\":\""
                + Base64.encodeToString(pcm, 0, n, Base64.NO_WRAP) + "\"}}}";
        if (ready && ws != null) {
            ws.send(msg);
        } else {
            queue.add(msg);
            while (queue.size() > MAX_QUEUE) queue.poll();
        }
    }

    /** True if this session can't be used any more (the server closed it while idle). */
    synchronized boolean dead() {
        return closed || (ws == null);
    }

    synchronized void close() {
        closed = true;
        if (ws != null) ws.close(1000, null);
        ws = null;
        queue.clear();
    }
}
