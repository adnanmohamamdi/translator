package com.pol.translator;

import android.content.Context;
import android.content.SharedPreferences;

/** User settings, saved on the phone. */
final class Prefs implements Conversation.Settings, Claude.Access, Gemini.Access, OnlineTranslator.Options, AudioConversation.Settings, RecordedEars.Memory {
    private final SharedPreferences sp;

    Prefs(Context c) {
        sp = c.getSharedPreferences("pol_settings", Context.MODE_PRIVATE);
    }

    @Override
    public String claudeKey() {
        String k = sp.getString("claude_key", "");
        if (k.isEmpty()) k = sp.getString("api_key", "");          // key saved by version 2
        return k.replaceAll("\\s+", "");
    }
    void setClaudeKey(String v) { sp.edit().putString("claude_key", v.trim()).apply(); }

    /** Claude.FAST / BALANCED / BEST */
    @Override
    public int quality() { return sp.getInt("quality", Claude.BALANCED); }
    void setQuality(int v) { sp.edit().putInt("quality", v).apply(); }

    @Override
    public String system(boolean fromPersian) {
        return Prompts.system(fromPersian, tone(), current(), glossary(), true);
    }

    @Override
    public String audioSystem(int mode) {
        return Prompts.audio(mode, current(), glossary());
    }

    /** The speech service that can listen to recordings. */
    @Override
    public String audioService() { return sp.getString("audio_service", ""); }
    @Override
    public void setAudioService(String s) { if (!s.equals(audioService())) sp.edit().putString("audio_service", s).apply(); }

    /** No service on this phone can; the conversation then goes by turns. */
    boolean noRecordings() { return sp.getBoolean("no_recordings", false); }
    void setNoRecordings(boolean v) { sp.edit().putBoolean("no_recordings", v).apply(); }

    /** Words the recognizer should expect. */
    java.util.ArrayList<String> hints(boolean persian) {
        java.util.ArrayList<String> out = new java.util.ArrayList<>();
        for (String w : glossary().split("[,،;\\n=]")) {
            Boolean p = Script.isPersian(w);
            if (p != null && p == persian) out.add(w.trim());
        }
        for (String[] t : current().terms) out.add(t[persian ? 0 : 1]);
        return out;
    }

    /** Optional: raises the free online translator's daily limit tenfold. */
    @Override
    public String email() { return sp.getString("email", "").trim(); }
    void setEmail(String v) { sp.edit().putString("email", v.trim()).apply(); }

    static final int FREE = 0, GEMINI = 1, CLAUDE = 2;
    int engine() { return sp.getInt("engine2", FREE); }
    void setEngine(int v) { sp.edit().putInt("engine2", v).apply(); }

    @Override
    public String geminiKey() { return sp.getString("gemini_key", "").replaceAll("\\s+", ""); }
    void setGeminiKey(String v) { sp.edit().putString("gemini_key", v.trim()).apply(); }

    @Override
    public int tone() { return Scenarios.TOP; }

    int scenario() { return Math.min(sp.getInt("scenario", 0), Scenarios.ALL.length - 1); }
    void setScenario(int v) { sp.edit().putInt("scenario", v).apply(); }
    Scenarios.Scenario current() { return Scenarios.ALL[scenario()]; }

    String glossary() { return sp.getString("glossary", "").trim(); }
    void setGlossary(String v) { sp.edit().putString("glossary", v.trim()).apply(); }

    @Override
    public boolean autoSpeak() { return sp.getBoolean("auto_speak", true); }
    void setAutoSpeak(boolean v) { sp.edit().putBoolean("auto_speak", v).apply(); }

    @Override
    public boolean showEnglish() { return sp.getBoolean("show_english", true); }
    void setShowEnglish(boolean v) { sp.edit().putBoolean("show_english", v).apply(); }

    /** Extra wait after the speaker pauses, in case they continue. */
    @Override
    public long pauseMs() { return sp.getInt("pause_ms4", 1200); }
    void setPauseMs(int v) { sp.edit().putInt("pause_ms4", v).apply(); }

}
