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

    boolean formal() { return sp.getBoolean("formal", true); }
    void setFormal(boolean v) { sp.edit().putBoolean("formal", v).apply(); }

    boolean showEnglish() { return sp.getBoolean("show_english", true); }
    void setShowEnglish(boolean v) { sp.edit().putBoolean("show_english", v).apply(); }

    /** How long a quiet period ends a speaker's turn. */
    int pauseMs() { return sp.getInt("pause_ms", 900); }
    void setPauseMs(int v) { sp.edit().putInt("pause_ms", v).apply(); }
}
