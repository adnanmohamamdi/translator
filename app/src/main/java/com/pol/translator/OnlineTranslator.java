package com.pol.translator;

import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * Free online translation without a key (MyMemory). Everyday sentences come from the phrasebook;
 * without internet the phone's own, much rougher translator helps out.
 */
final class OnlineTranslator implements Conversation.Translator {

    interface Options extends PhoneTranslator.Tone {
        String email();
        boolean showEnglish();
    }

    interface Net {
        boolean get();
    }

    static final String QUOTA = "سهمیهٔ رایگان امروز تمام شد. اینجا بزنید و ایمیلتان را بنویسید تا ده برابر شود.";

    private static final class Quota extends IOException { }

    static String base = "https://api.mymemory.translated.net/get";

    private final Options options;
    private final PhoneTranslator offline;
    private final Net hasInternet;
    private final PhoneTranslator.Status status;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newFixedThreadPool(3);
    private final OkHttpClient http = new OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS)
            .callTimeout(9, TimeUnit.SECONDS).build();

    OnlineTranslator(Options options, PhoneTranslator offline, Net hasInternet, PhoneTranslator.Status status) {
        this.hasInternet = hasInternet;
        this.options = options;
        this.offline = offline;
        this.status = status;
    }

    @Override
    public Runnable translate(boolean fromPersian, String text, String system, String user, Callback cb) {
        final boolean[] over = {false};
        final Runnable[] fallback = {null};
        final String from = fromPersian ? "fa" : "ko", to = fromPersian ? "ko" : "fa";
        io.execute(() -> {
            String result;
            try {
                String known = Phrasebook.find(text, fromPersian);
                result = known != null ? known : all(Phrasebook.sentences(text, fromPersian), from, to);
                if (known == null && fromPersian && text.contains("استاد")) result = result.replace("선생님", "교수님");
                if (known == null && fromPersian && options.tone() == Scenarios.TOP) result = Phrasebook.formal(result);
            } catch (Exception e) {
                boolean quota = e instanceof Quota;
                main.post(() -> {
                    if (over[0]) return;
                    if (quota) {
                        status.onStatus(QUOTA);
                        cb.onError("سهمیهٔ امروز تمام شد");       // never the rough translator in its place
                        return;
                    }
                    if (!hasInternet.get() && offline.ready()) {
                        fallback[0] = offline.translate(fromPersian, text, system, user, cb);
                    } else {
                        cb.onError("اینترنت وصل نیست یا سرویس ترجمه پاسخ نمی‌دهد");
                    }
                });
                return;
            }
            final String out = result;
            main.post(() -> {
                if (over[0]) return;
                status.onStatus("");
                cb.onTranslation(Reply.OK, out);
            });
            // Without an email the daily allowance is small: keep it for the translations.
            if (over[0] || !options.showEnglish() || options.email().isEmpty()) {
                main.post(() -> {
                    if (!over[0]) cb.onDetails("", "");
                });
                return;
            }
            String check = "";
            try {
                check = all(out, to, "en");            // what the listener really gets, so mistakes show
            } catch (Exception e) {
                android.util.Log.w("Pol", "English check failed: " + e);
            }
            final String english = check;
            main.post(() -> {
                if (!over[0]) cb.onDetails(english, "");
            });
        });
        return () -> {
            over[0] = true;
            if (fallback[0] != null) fallback[0].run();
        };
    }

    private String all(String text, String from, String to) throws Exception {
        StringBuilder b = new StringBuilder();
        for (String part : Phrasebook.split(text, 480)) {
            if (b.length() > 0) b.append(' ');
            b.append(one(part, from, to));
        }
        return b.toString();
    }

    private String one(String text, String from, String to) throws Exception {
        IOException last = null;
        for (int i = 0; i < 2; i++) {
            HttpUrl.Builder url = HttpUrl.get(base).newBuilder().addQueryParameter("q", text)
                    .addQueryParameter("langpair", from + "|" + to);
            if (!options.email().isEmpty()) url.addQueryParameter("de", options.email());
            try (Response r = http.newCall(new Request.Builder().url(url.build()).build()).execute()) {
                String body = r.body() == null ? "" : r.body().string();
                if (r.code() == 429 || body.contains("MYMEMORY WARNING")) throw new Quota();
                if (!r.isSuccessful()) throw new IOException("HTTP " + r.code());
                String t = choose(new JSONObject(body), to);
                if (t.isEmpty()) {
                    if (BuildConfig.DEBUG) android.util.Log.w("Pol", "Unusable answer: " + body);
                    throw new IOException("no translation");
                }
                return t;
            } catch (Quota e) {
                throw e;
            } catch (IOException e) {
                last = e;
            }
        }
        throw last;
    }

    /**
     * The service mixes machine translation with sentences people once stored. A stored sentence that is
     * only similar may say something else (another number, a negation), so it is never used.
     */
    private static String choose(JSONObject r, String to) {
        JSONArray m = r.optJSONArray("matches");
        for (int i = 0; m != null && i < m.length(); i++) {
            JSONObject x = m.optJSONObject(i);
            if (x != null && x.optString("created-by").startsWith("MT")) {
                String t = clean(x.optString("translation"), to);
                if (!t.isEmpty()) return t;
            }
        }
        JSONObject d = r.optJSONObject("responseData");
        if (d == null || !r.optString("responseStatus", "200").equals("200")) return "";
        double match = d.optDouble("match", 0);
        return match >= 0.99 || Math.abs(match - 0.85) < 0.001 ? clean(d.optString("translatedText"), to) : "";
    }

    private static String clean(String t, String to) {
        t = android.text.Html.fromHtml(t, android.text.Html.FROM_HTML_MODE_LEGACY).toString().trim();
        Boolean persian = Script.isPersian(t);
        if (to.equals("en")) return persian == null ? t : "";
        // Names and numbers alone have no script; anything in the other script is not a translation.
        return persian != null && persian != to.equals("fa") ? "" : t;
    }

    void close() {
        io.shutdown();
    }
}
