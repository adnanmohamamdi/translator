package com.pol.translator;

import com.google.android.gms.tasks.Task;
import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.common.model.DownloadConditions;
import com.google.mlkit.nl.translate.TranslateLanguage;
import com.google.mlkit.nl.translate.Translation;
import com.google.mlkit.nl.translate.Translator;
import com.google.mlkit.nl.translate.TranslatorOptions;

/**
 * Google's translator on the phone itself, for when there is no internet. It goes through English
 * and makes serious mistakes, so its results are marked.
 */
final class PhoneTranslator implements Conversation.Translator {

    interface Status {
        void onStatus(String message);           // empty: ready
    }

    interface Tone {
        int tone();
    }

    private final Tone tone;
    private final Translator faEn = client(TranslateLanguage.PERSIAN, TranslateLanguage.ENGLISH);
    private final Translator enKo = client(TranslateLanguage.ENGLISH, TranslateLanguage.KOREAN);
    private final Translator koEn = client(TranslateLanguage.KOREAN, TranslateLanguage.ENGLISH);
    private final Translator enFa = client(TranslateLanguage.ENGLISH, TranslateLanguage.PERSIAN);
    private Task<Void> download;

    PhoneTranslator(Tone tone) {
        this.tone = tone;
    }

    private static Translator client(String from, String to) {
        return Translation.getClient(new TranslatorOptions.Builder().setSourceLanguage(from).setTargetLanguage(to).build());
    }

    /** Downloads the language models once, over Wi-Fi; does nothing if they are there. */
    void prepare() {
        if (download != null && (!download.isComplete() || download.isSuccessful())) return;
        DownloadConditions wifi = new DownloadConditions.Builder().requireWifi().build();
        download = Tasks.whenAll(faEn.downloadModelIfNeeded(wifi), enKo.downloadModelIfNeeded(wifi),
                koEn.downloadModelIfNeeded(wifi), enFa.downloadModelIfNeeded(wifi));
    }

    boolean ready() {
        return download != null && download.isSuccessful();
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
        first.translate(Phrasebook.prepare(text, fromPersian))
                .onSuccessTask(en -> {
                    english[0] = en;
                    return known != null ? Tasks.forResult(known) : second.translate(en);
                })
                .addOnSuccessListener(out -> {
                    if (over[0]) return;
                    if (known == null) {
                        cb.onTranslation(out.trim().isEmpty() ? Reply.UNCLEAR : Reply.ROUGH,
                                fromPersian && tone.tone() == Scenarios.TOP ? Phrasebook.formal(out) : out);
                    }
                    cb.onDetails((known == null ? "⚠ آفلاین و کم‌دقت · " : "") + english[0], "");
                })
                .addOnFailureListener(e -> {
                    if (!over[0] && known == null) {
                        cb.onError("ترجمه انجام نشد؛ اینترنت را بررسی کنید");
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
