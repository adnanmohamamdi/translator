package com.pol.translator;

import android.content.Context;
import android.content.SharedPreferences;

/** User settings, saved on the phone. */
final class Prefs {
    private final SharedPreferences sp;

    Prefs(Context c) {
        sp = c.getSharedPreferences("pol_settings", Context.MODE_PRIVATE);
    }

    String claudeKey() {
        String k = sp.getString("claude_key", "");
        if (k.isEmpty()) k = sp.getString("api_key", "");          // key saved by version 2
        return k.replaceAll("\\s+", "");
    }
    void setClaudeKey(String v) { sp.edit().putString("claude_key", v.trim()).apply(); }

    /** Sonnet (more accurate) instead of Haiku (faster). */
    boolean accurate() { return sp.getBoolean("accurate", true); }
    void setAccurate(boolean v) { sp.edit().putBoolean("accurate", v).apply(); }

    int tone() { return sp.getInt("tone", Scenarios.TOP); }
    void setTone(int v) { sp.edit().putInt("tone", v).apply(); }

    int scenario() { return Math.min(sp.getInt("scenario", 0), Scenarios.ALL.length - 1); }
    void setScenario(int v) { sp.edit().putInt("scenario", v).apply(); }
    Scenarios.Scenario current() { return Scenarios.ALL[scenario()]; }

    String glossary() { return sp.getString("glossary", "").trim(); }
    void setGlossary(String v) { sp.edit().putString("glossary", v.trim()).apply(); }

    boolean autoSpeak() { return sp.getBoolean("auto_speak", true); }
    void setAutoSpeak(boolean v) { sp.edit().putBoolean("auto_speak", v).apply(); }

    boolean showEnglish() { return sp.getBoolean("show_english", true); }
    void setShowEnglish(boolean v) { sp.edit().putBoolean("show_english", v).apply(); }

    /** Extra wait after the speaker pauses, in case they continue. */
    int pauseMs() { return sp.getInt("pause_ms2", 900); }
    void setPauseMs(int v) { sp.edit().putInt("pause_ms2", v).apply(); }
}
