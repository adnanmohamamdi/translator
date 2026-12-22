package com.pol.translator;

import com.google.android.gms.tasks.Task;
import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.nl.translate.TranslateLanguage;
import com.google.mlkit.nl.translate.Translation;
import com.google.mlkit.nl.translate.Translator;
import com.google.mlkit.nl.translate.TranslatorOptions;

/**
 * Google's translator on the phone itself: free, no key, works offline after one download.
 * It goes through English, which is also shown as the check line.
 */
final class PhoneTranslator implements Conversation.Translator {

    interface Status {
        void onStatus(String message);           // empty: ready
    }

    interface Tone {
        int tone();
    }

    private final Status status;
    private final Tone tone;
    private final Translator faEn = client(TranslateLanguage.PERSIAN, TranslateLanguage.ENGLISH);
    private final Translator enKo = client(TranslateLanguage.ENGLISH, TranslateLanguage.KOREAN);
    private final Translator koEn = client(TranslateLanguage.KOREAN, TranslateLanguage.ENGLISH);
    private final Translator enFa = client(TranslateLanguage.ENGLISH, TranslateLanguage.PERSIAN);
    private Task<Void> download;

    PhoneTranslator(Tone tone, Status status) {
        this.tone = tone;
        this.status = status;
    }

    private static Translator client(String from, String to) {
        return Translation.getClient(new TranslatorOptions.Builder().setSourceLanguage(from).setTargetLanguage(to).build());
    }

    /** Downloads the language models once; does nothing if they are there. */
    Task<Void> prepare() {
        if (download != null && (!download.isComplete() || download.isSuccessful())) return download;
        status.onStatus("⬇️ آماده‌سازی مترجم گوشی؛ بار اول دانلود می‌شود (حدود ۶۰ مگابایت)…");
        download = Tasks.whenAll(faEn.downloadModelIfNeeded(), enKo.downloadModelIfNeeded(),
                koEn.downloadModelIfNeeded(), enFa.downloadModelIfNeeded());
        download.addOnSuccessListener(v -> status.onStatus(""));
        download.addOnFailureListener(e -> status.onStatus("✗ مترجم گوشی دانلود نشد. اینترنت را وصل کنید و اینجا بزنید."));
        return download;
    }

    @Override
    public Runnable translate(boolean fromPersian, String text, String system, String user, Callback cb) {
        final boolean[] over = {false};
        String known = Phrasebook.find(text, fromPersian);
        if (known != null) {
            // Never from inside translate(): the caller must finish first.
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                if (!over[0]) cb.onTranslation(Reply.OK, known);
            });
        }
        Translator first = fromPersian ? faEn : koEn, second = fromPersian ? enKo : enFa;
        String[] english = {""};
        prepare().onSuccessTask(v -> first.translate(Phrasebook.prepare(text, fromPersian)))
                .onSuccessTask(en -> {
                    english[0] = en;
                    return known != null ? Tasks.forResult(known) : second.translate(en);
                })
                .addOnSuccessListener(out -> {
                    if (over[0]) return;
                    if (known == null) {
                        cb.onTranslation(out.trim().isEmpty() ? Reply.UNCLEAR : Reply.OK,
                                fromPersian && tone.tone() == Scenarios.TOP ? Phrasebook.formal(out) : out);
                    }
                    cb.onDetails(english[0], "");
                })
                .addOnFailureListener(e -> {
                    if (!over[0] && known == null) {
                        cb.onError("مترجم گوشی هنوز آماده نیست؛ اینترنت را وصل کنید تا یک بار دانلود شود");
                    }
                });
        return () -> over[0] = true;
    }

    void close() {
        faEn.close();
        enKo.close();
        koEn.close();
        enFa.close();
    }
}
