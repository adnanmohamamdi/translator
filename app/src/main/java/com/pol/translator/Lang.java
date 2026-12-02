package com.pol.translator;

import com.google.mlkit.nl.translate.TranslateLanguage;

import java.util.Locale;

/** The two languages of the app. */
public final class Lang {
    public final String tag;       // speech recognizer language tag
    public final String mlkit;     // ML Kit translate code
    public final String label;     // label shown in the UI
    public final String english;   // name used in prompts
    public final Locale locale;    // text-to-speech locale

    private Lang(String tag, String mlkit, String label, String english, Locale locale) {
        this.tag = tag;
        this.mlkit = mlkit;
        this.label = label;
        this.english = english;
        this.locale = locale;
    }

    public static final Lang KO = new Lang("ko-KR", TranslateLanguage.KOREAN, "한국어", "Korean", Locale.KOREA);
    public static final Lang FA = new Lang("fa-IR", TranslateLanguage.PERSIAN, "فارسی", "Persian (Farsi)", new Locale("fa", "IR"));

    public Lang other() {
        return this == KO ? FA : KO;
    }
}
