package com.pol.translator;

import android.content.Context;
import android.content.SharedPreferences;

/** User settings, saved on the phone. */
public final class Prefs {
    public static final int MODE_FAST = 0;
    public static final int MODE_BALANCED = 1;
    public static final int MODE_ACCURATE = 2;

    private final SharedPreferences sp;

    public Prefs(Context c) {
        sp = c.getSharedPreferences("pol_settings", Context.MODE_PRIVATE);
    }

    public int mode() { return sp.getInt("mode", MODE_BALANCED); }
    public void setMode(int m) { sp.edit().putInt("mode", m).apply(); }

    // Off by default: some phones' speech services silently ignore the cleaned audio stream.
    public boolean advancedNoise() { return sp.getBoolean("advanced_noise_v2", false); }
    public void setAdvancedNoise(boolean v) { sp.edit().putBoolean("advanced_noise_v2", v).apply(); }

    /** Use Google's own voice-input window (works on every phone, but no live text). */
    public boolean compatVoice() { return sp.getBoolean("compat_voice", false); }
    public void setCompatVoice(boolean v) { sp.edit().putBoolean("compat_voice", v).apply(); }

    /** Anthropic-compatible endpoint: Claude by default; also works with e.g. z.ai (GLM). */
    public String baseUrl() {
        String u = sp.getString("base_url", "").trim();
        if (u.isEmpty()) u = "https://api.anthropic.com";
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        if (u.endsWith("/v1/messages")) u = u.substring(0, u.length() - "/v1/messages".length());
        return u;
    }
    public void setBaseUrl(String v) { sp.edit().putString("base_url", v == null ? "" : v.trim()).apply(); }

    public boolean autoSpeak() { return sp.getBoolean("auto_speak", true); }
    public void setAutoSpeak(boolean v) { sp.edit().putBoolean("auto_speak", v).apply(); }

    public boolean formal() { return sp.getBoolean("formal", true); }
    public void setFormal(boolean v) { sp.edit().putBoolean("formal", v).apply(); }

    public String apiKey() {
        String k = sp.getString("api_key", "").replaceAll("\\s+", "");
        if (k.regionMatches(true, 0, "Bearer", 0, 6)) k = k.substring(6);
        return k;
    }
    public void setApiKey(String v) { sp.edit().putString("api_key", v == null ? "" : v.trim()).apply(); }

    public String model() {
        String m = sp.getString("model", "").trim();
        return m.isEmpty() ? "claude-haiku-5-5" : m;
    }
    public void setModel(String v) { sp.edit().putString("model", v == null ? "" : v.trim()).apply(); }

    // ---- AI provider: "gemini" (Google) or "anthropic" (Claude / GLM / compatible)
    public String provider() { return sp.getString("provider", "gemini"); }
    public void setProvider(String v) { sp.edit().putString("provider", v).apply(); }
    public boolean useGemini() { return "gemini".equals(provider()); }

    public String geminiKey() { return sp.getString("gemini_key", "").replaceAll("\\s+", ""); }
    public void setGeminiKey(String v) { sp.edit().putString("gemini_key", v == null ? "" : v.trim()).apply(); }

    public String geminiModel() {
        String m = sp.getString("gemini_model", "").trim();
        return m.isEmpty() ? "gemini-3.5-flash" : m;
    }
    public void setGeminiModel(String v) { sp.edit().putString("gemini_model", v == null ? "" : v.trim()).apply(); }

    /** The Gemini model that answered last (used first next time). */
    public String geminiWorkingModel() { return sp.getString("gemini_working_model", ""); }
    public void setGeminiWorkingModel(String v) { sp.edit().putString("gemini_working_model", v).apply(); }

    public String lastCrash() { return sp.getString("last_crash", ""); }
    @android.annotation.SuppressLint("ApplySharedPref")
    public void setLastCrash(String v) { sp.edit().putString("last_crash", v).commit(); }

    /** True when an AI translation service is configured. */
    public boolean hasLlm() { return useGemini() ? !geminiKey().isEmpty() : !apiKey().isEmpty(); }
    public String llmKey() { return useGemini() ? geminiKey() : apiKey(); }

    /** Which speech service worked last (index into the phone's list). */
    public int serviceIndex() { return sp.getInt("svc_idx", 0); }
    public void setServiceIndex(int i) { sp.edit().putInt("svc_idx", i).apply(); }

    /** Show an English translation next to everything (to double-check). */
    public boolean showEnglish() { return sp.getBoolean("show_english", true); }
    public void setShowEnglish(boolean v) { sp.edit().putBoolean("show_english", v).apply(); }

    /** In auto conversation mode: how long a pause ends a speaker's whole turn. */
    public int turnPauseMs() {
        int m = mode();
        if (m == MODE_FAST) return 1200;
        if (m == MODE_BALANCED) return 1700;
        return 2300;
    }

    /** How long a pause ends a sentence: shorter = faster, longer = fewer cut-off sentences. */
    public int silenceMs() {
        int m = mode();
        if (m == MODE_FAST) return 600;
        if (m == MODE_BALANCED) return 800;
        return 1100;
    }
}
