package com.pol.translator;

import android.os.Handler;
import android.os.Looper;

import java.util.Collections;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Hears both languages without any key: the sound itself tells which language it is, then the phone's
 * recognizer for exactly that language writes it down, and the chosen translator translates it.
 */
final class FreeInterpreter implements AudioConversation.Interpreter {

    interface Lost {
        void onUnsupported();
    }

    private static final float UNSURE = 1.5f;

    private final LanguageId language;
    private final RecordedEars ears;
    private final Conversation.Translator translator;
    private final Conversation.Settings settings;
    private final Lost lost;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private Boolean last;

    FreeInterpreter(LanguageId language, RecordedEars ears, Conversation.Translator translator, Conversation.Settings settings, Lost lost) {
        this.language = language;
        this.ears = ears;
        this.translator = translator;
        this.settings = settings;
        this.lost = lost;
    }

    void prepare() {
        io.execute(() -> {
            try {
                language.load();
            } catch (Throwable e) {
                android.util.Log.w("Pol", "Language detection: " + e);
            }
        });
    }

    @Override
    public Runnable listen(byte[] pcm, int mode, String system, String context, Callback cb) {
        final boolean[] over = {false};
        final Runnable[] cancel = {null};
        io.execute(() -> {
            float s;
            try {
                s = mode == Conversation.FROM_FA ? 99 : mode == Conversation.FROM_KO ? -99 : language.score(pcm);
            } catch (Throwable e) {                        // includes a phone without the native library
                android.util.Log.w("Pol", "Language detection: " + e);
                main.post(() -> {
                    if (over[0]) return;
                    cb.onDone("<lang>none</lang>");
                    lost.onUnsupported();
                });
                return;
            }
            android.util.Log.i("Pol", "Language score " + s);
            main.post(() -> {
                if (over[0]) return;
                // A doubtful sound right after a sure one is most likely the same speaker going on.
                boolean persian = Math.abs(s) < 0.4f && last != null && !context.isEmpty() ? last : s > 0;
                recognize(pcm, persian, Math.abs(s) < UNSURE * 2, over, cancel, context, cb);
            });
        });
        return () -> {
            over[0] = true;
            if (cancel[0] != null) cancel[0].run();
        };
    }

    private void recognize(byte[] pcm, boolean persian, boolean tryOther, boolean[] over, Runnable[] cancel, String context, Callback cb) {
        cancel[0] = ears.recognize(pcm, persian, new RecordedEars.Result() {
            @Override
            public void onWords(String text) {
                if (over[0]) return;
                last = persian;
                translate(text, persian, over, cancel, context, cb);
            }

            @Override
            public void onNothing() {
                if (over[0]) return;
                if (tryOther) recognize(pcm, !persian, false, over, cancel, context, cb);
                else cb.onDone("<lang>none</lang>");
            }

            @Override
            public void onError(String message) {
                if (!over[0]) cb.onError(message);
            }

            @Override
            public void onUnsupported() {
                if (over[0]) return;
                cb.onDone("<lang>none</lang>");
                lost.onUnsupported();
            }
        });
    }

    private void translate(String text, boolean persian, boolean[] over, Runnable[] cancel, String context, Callback cb) {
        String head = "<lang>" + (persian ? "fa" : "ko") + "</lang><src>" + plain(text) + "</src>";
        cb.onProgress(head);
        String[] said = {""};
        cancel[0] = translator.translate(persian, text, settings.system(persian),
                Prompts.user(context.isEmpty() ? Collections.<String>emptyList() : Collections.singletonList(context), text, "", persian),
                new Conversation.Translator.Callback() {
                    @Override
                    public void onProgress(String t) {
                        if (!over[0]) cb.onProgress(head + "<t>" + plain(t));
                    }

                    @Override
                    public void onTranslation(int status, String t) {
                        if (over[0]) return;
                        if (status != Reply.OK) {
                            cb.onError("جمله روشن نبود یا اینترنت ضعیف است");
                            over[0] = true;
                            return;
                        }
                        said[0] = head + "<t>" + plain(t) + "</t>";
                        cb.onDone(said[0]);
                    }

                    @Override
                    public void onDetails(String english, String corrected) {
                        if (!over[0] && !english.isEmpty()) cb.onProgress(said[0] + "<en>" + plain(english) + "</en>");
                    }

                    @Override
                    public void onError(String message) {
                        if (!over[0]) cb.onError(message);
                    }
                });
    }

    private static String plain(String s) {
        return s.replace('<', ' ').replace('>', ' ');
    }

    void close() {
        io.shutdown();
    }
}
