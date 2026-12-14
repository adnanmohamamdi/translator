package com.pol.translator;

import android.content.Context;
import android.content.SharedPreferences;

/** User settings, saved on the phone (same file as version 2, so the key is kept). */
final class Prefs {
    private final SharedPreferences sp;

    Prefs(Context c) {
        sp = c.getSharedPreferences("pol_settings", Context.MODE_PRIVATE);
    }

    String geminiKey() { return sp.getString("gemini_key", "").replaceAll("\\s+", ""); }
    void setGeminiKey(String v) { sp.edit().putString("gemini_key", v.trim()).apply(); }

    boolean autoSpeak() { return sp.getBoolean("auto_speak", true); }
    void setAutoSpeak(boolean v) { sp.edit().putBoolean("auto_speak", v).apply(); }

    /** Speech level, Scenarios.TOP / POLITE / FRIENDLY. Default: the highest honorific level. */
    int tone() { return sp.getInt("tone", Scenarios.TOP); }
    void setTone(int v) { sp.edit().putInt("tone", v).apply(); }

    int scenario() { return Math.min(sp.getInt("scenario", 0), Scenarios.ALL.length - 1); }
    void setScenario(int v) { sp.edit().putInt("scenario", v).apply(); }

    Scenarios.Scenario current() { return Scenarios.ALL[scenario()]; }

    boolean showEnglish() { return sp.getBoolean("show_english", true); }
    void setShowEnglish(boolean v) { sp.edit().putBoolean("show_english", v).apply(); }

    /** Optional Anthropic key: if set, Claude writes the final translation (paid by the key owner). */
    String claudeKey() { return sp.getString("claude_key", "").replaceAll("\\s+", ""); }
    void setClaudeKey(String v) { sp.edit().putString("claude_key", v.trim()).apply(); }

    /** Re-translate each finished turn carefully (about 2 s slower, much more accurate). */
    boolean accurate() { return sp.getBoolean("accurate", true); }
    void setAccurate(boolean v) { sp.edit().putBoolean("accurate", v).apply(); }

    /** Names and terms the translation must keep (people, places, subjects). */
    String glossary() { return sp.getString("glossary", "").trim(); }
    void setGlossary(String v) { sp.edit().putString("glossary", v.trim()).apply(); }

    /** How long a quiet period ends a speaker's turn. */
    int pauseMs() { return sp.getInt("pause_ms", 900); }
    void setPauseMs(int v) { sp.edit().putInt("pause_ms", v).apply(); }
}
