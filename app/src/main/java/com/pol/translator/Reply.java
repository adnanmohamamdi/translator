package com.pol.translator;

/** Claude's answer: status, then the translation, then the check line and the corrected transcript. */
final class Reply {
    static final int OK = 0, WRONG = 1, UNCLEAR = 2;
    /** Usable, but a rough offline translation: shown with a warning, not read aloud by itself. */
    static final int ROUGH = 3;

    /** Text of a finished tag, or null while it is still arriving. */
    static String done(CharSequence all, String tag) {
        String s = all.toString();
        int a = s.indexOf("<" + tag + ">");
        if (a < 0) return null;
        int b = s.indexOf("</" + tag + ">", a);
        return b < 0 ? null : s.substring(a + tag.length() + 2, b).trim();
    }

    /** Text of a tag so far, without a half-received closing tag. */
    static String soFar(CharSequence all, String tag) {
        String s = all.toString();
        int a = s.indexOf("<" + tag + ">");
        if (a < 0) return "";
        s = s.substring(a + tag.length() + 2);
        int b = s.indexOf('<');
        return (b < 0 ? s : s.substring(0, b)).trim();
    }

    static int status(CharSequence all) {
        String s = done(all, "status");
        if (s == null) return OK;
        s = s.toLowerCase(java.util.Locale.ROOT);
        return s.contains("wrong") ? WRONG : s.contains("unclear") ? UNCLEAR : OK;
    }

    /** The translation of a complete answer, also if the model forgot (some of) the tags. */
    static String translation(CharSequence all) {
        String t = done(all, "t");
        if (t != null) return t;
        t = soFar(all, "t");
        if (!t.isEmpty()) return t;
        return all.toString().contains("<") ? "" : all.toString().trim();
    }
}
