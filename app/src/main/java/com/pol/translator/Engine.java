package com.pol.translator;

import android.annotation.SuppressLint;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.AutomaticGainControl;
import android.media.audiofx.NoiseSuppressor;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

/** Microphone, the two live sessions, end-of-turn detection and playback. Main thread API. */
final class Engine implements LiveSession.Listener {

    /** Which way to listen. AUTO hears both people; the others are one sentence at a time. */
    static final int AUTO = 0, FROM_FA = 1, FROM_KO = 2;

    interface Listener {
        void onState();
        void onLive(int ch, String source, String translation);
        void onTurn(Turns.Turn turn);
        void onRefined(Turns.Turn turn);
        void onLevel(float level);
        void onError(String message);
    }

    private final Prefs prefs;
    private final Listener ui;
    private final TextAi ai;
    private final java.io.ByteArrayOutputStream micAudio = new java.io.ByteArrayOutputStream();   // mic audio of this turn
    private final java.util.ArrayDeque<String> history = new java.util.ArrayDeque<>();
    private int refining;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Turns turns = new Turns();
    private final Player player;
    private final LiveSession[] sessions = new LiveSession[2];
    private String sessionConfig = "";

    private Mic mic;
    private volatile int mode = AUTO;
    private volatile boolean draining;       // sentence mode: finished speaking, waiting for the result
    private volatile long muteUntil;         // don't hear our own playback
    private volatile long lastVoice;
    private boolean running, heard, connected;
    private long startedAt, drainAt;

    Engine(Prefs prefs, TextAi ai, Listener ui) {
        this.prefs = prefs;
        this.ai = ai;
        this.ui = ui;
        this.player = new Player(() -> {
            muteUntil = SystemClock.elapsedRealtime() + 350;
            lastVoice = SystemClock.elapsedRealtime();
            ui.onState();
        });
    }

    boolean running() { return running; }
    int mode() { return mode; }
    boolean draining() { return draining; }
    boolean speaking() { return player.busy(); }
    boolean refining() { return refining > 0; }
    boolean connecting() { return running && !connected; }

    void start(int newMode) {
        stopMic();
        player.stop();
        turns.clear();
        takeHeard();
        mode = newMode;
        draining = false;
        heard = false;
        running = true;
        startedAt = lastVoice = SystemClock.elapsedRealtime();
        main.removeCallbacks(idleClose);
        muteUntil = 0;
        connect();
        mic = new Mic();
        mic.start();
        main.removeCallbacks(tick);
        main.post(tick);
        ui.onState();
    }

    /** Sentence mode: the speaker tapped "done". */
    void finishSentence() {
        if (!running || mode == AUTO) return;
        draining = true;
        drainAt = SystemClock.elapsedRealtime();
        ui.onState();
    }

    void stop() {
        running = false;
        draining = false;
        main.removeCallbacks(tick);
        stopMic();
        turns.clear();
        closeWhenIdle();
        ui.onState();
    }

    private final Runnable idleClose = this::disconnect;

    private void closeWhenIdle() {
        main.removeCallbacks(idleClose);
        main.postDelayed(idleClose, 90000);
    }

    void stopSpeaking() {
        player.stop();
    }

    void replay(byte[] audio) {
        player.play(audio);
        ui.onState();
    }

    /** Also used after the key or tone changed, and when leaving the app. */
    void disconnect() {
        for (int i = 0; i < 2; i++) {
            if (sessions[i] != null) sessions[i].close();
            sessions[i] = null;
        }
        connected = false;
    }

    void release() {
        stop();
        disconnect();
        player.release();
    }

    private void connect() {
        String config = prefs.geminiKey() + prefs.formal();
        if (!config.equals(sessionConfig)) disconnect();
        sessionConfig = config;
        for (int ch = 0; ch < 2; ch++) {
            if (sessions[ch] != null && !sessions[ch].dead()) continue;
            if (sessions[ch] != null) sessions[ch].close();
            connected = false;
            sessions[ch] = new LiveSession(ch, prefs.geminiKey(), instruction(ch), this);
        }
    }

    private String instruction(int ch) {
        boolean formal = prefs.formal();
        if (ch == Turns.FA) {
            return "Only Korean and Persian are spoken. Translate Korean speech into natural Persian. " + (formal
                    ? "Use polite, formal Persian and address the listener as «شما»."
                    : "Use friendly, colloquial Persian and address the listener as «تو».");
        }
        return "Only Korean and Persian are spoken. Translate Persian speech into natural Korean. " + (formal
                ? "Use polite formal Korean (존댓말)." : "Use friendly casual Korean (반말).");
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            long now = SystemClock.elapsedRealtime();
            if (!player.busy()) {
                Turns.Turn t = turns.poll(now, now - lastVoice, prefs.pauseMs());
                if (t != null) deliver(t);
            }
            if (running && mode != AUTO && !turns.pending()) {
                if (draining && now - drainAt > Turns.ORPHAN_MS) {
                    stop();
                    ui.onError("چیزی شنیده نشد؛ دوباره امتحان کنید. / 다시 말씀해 주세요.");
                    return;
                }
                if (!draining && heard && now - lastVoice > prefs.pauseMs() + 300) finishSentence();
                else if (!draining && !heard && now - startedAt > 12000) stop();
            }
            if (running) main.postDelayed(this, 120);
        }
    };

    private void deliver(Turns.Turn t) {
        byte[] mic = takeHeard();
        t.refining = prefs.accurate() && mic.length >= 6400;
        ui.onTurn(t);
        if (mode != AUTO) {
            running = false;
            draining = false;
            stopMic();
            closeWhenIdle();
        }
        if (!t.refining) {
            remember(t);
            if (prefs.autoSpeak()) player.play(t.audio);
            ui.onState();
            return;
        }
        refining++;
        boolean persian = t.channel == Turns.KO;
        String from = persian ? "Persian (Farsi)" : "Korean", to = persian ? "Korean" : "Persian (Farsi)";
        ai.refine(prefs.geminiKey(), Pcm.wav(mic, 16000), from, to, register(persian), t.source, t.translation,
                context(), new TextAi.Refined() {
                    @Override
                    public void onResult(String source, String translation, String english) {
                        if (!source.isEmpty()) t.source = source;
                        t.translation = translation;
                        t.english = english;
                        withClaude(t, from, to, persian, true);
                    }

                    @Override
                    public void onError(String message) {
                        withClaude(t, from, to, persian, false);
                    }
                });
        ui.onState();
    }

    /** With the user's own Claude key, Claude writes the final translation; without it, Gemini's stays. */
    private void withClaude(Turns.Turn t, String from, String to, boolean toKorean, boolean refined) {
        String key = prefs.claudeKey();
        if (key.isEmpty() || t.source.isEmpty()) {
            finish(t, refined);
            return;
        }
        String sys = "You are an expert professional interpreter between Korean and Persian (Farsi) in live "
                + "conversations in Korea. Translate the speaker's " + from + " utterance into " + to + " so the listener "
                + "understands exactly what was meant: faithful to meaning and intent, natural as a native speaker would "
                + "say it, never word-for-word. Keep names, numbers, dates, prices and units exactly; add or omit nothing. "
                + "The utterance comes from speech recognition and may contain small errors: infer the intended meaning "
                + "from context. " + register(toKorean) + " Also give an English translation. "
                + "Respond only with JSON: {\"translation\": \"...\", \"english\": \"...\"}.";
        ai.claude(key, sys, context() + "Utterance (" + from + "): " + t.source, new TextAi.Callback() {
            @Override
            public void onResult(String r) {
                String[] j = TextAi.translationJson(r);
                if (j != null) {
                    t.translation = j[0];
                    if (!j[1].isEmpty()) t.english = j[1];
                }
                finish(t, refined || j != null);
            }

            @Override
            public void onError(String message) {
                finish(t, refined);
            }
        });
    }

    /** The accurate result is in (or failed): show it, then read it aloud. */
    private void finish(Turns.Turn t, boolean refined) {
        t.refining = false;
        t.refined = refined;
        remember(t);
        ui.onRefined(t);
        if (!prefs.autoSpeak() || !refined) {
            refining--;
            if (prefs.autoSpeak()) player.play(t.audio);
            ui.onState();
            return;
        }
        ai.speak(prefs.geminiKey(), t.translation, new TextAi.Speech() {
            @Override
            public void onResult(byte[] pcm) {
                refining--;
                t.spoken = pcm;
                player.play(pcm);
                ui.onState();
            }

            @Override
            public void onError(String message) {
                refining--;
                player.play(t.audio);            // the live voice: close, but may differ slightly
                ui.onState();
            }
        });
    }

    private String register(boolean toKorean) {
        if (toKorean) return prefs.formal()
                ? "Use polite, respectful Korean (존댓말, -습니다/-요 endings)."
                : "Use friendly casual Korean (반말), as between close friends.";
        return prefs.formal()
                ? "Use polite, natural Persian, addressing the listener as «شما»."
                : "Use warm colloquial Persian (محاوره‌ای), addressing the listener as «تو».";
    }

    private String context() {
        StringBuilder b = new StringBuilder();
        if (!prefs.glossary().isEmpty()) {
            b.append("Names and terms to keep exactly (with their spellings): ").append(prefs.glossary()).append("\n");
        }
        if (!history.isEmpty()) {
            b.append("Conversation so far (context only, do not translate):\n");
            for (String h : history) b.append(h).append('\n');
        }
        return b.toString();
    }

    private void remember(Turns.Turn t) {
        history.add((t.channel == Turns.KO ? "Persian speaker: " : "Korean speaker: ") + t.source + "  →  " + t.translation);
        while (history.size() > 8) history.removeFirst();
    }

    /** Microphone audio since the last turn, without the silence around it (max 50 s). */
    private byte[] takeHeard() {
        byte[] all;
        synchronized (micAudio) {
            all = micAudio.toByteArray();
            micAudio.reset();
        }
        return Pcm.trim(all, 3200, 4, 50 * 32000);
    }

    private void stopMic() {
        if (mic != null) mic.quit();
        mic = null;
    }

    // ---- session events

    private boolean wanted(int ch) {
        return running && (mode == AUTO || (mode == FROM_FA ? ch == Turns.KO : ch == Turns.FA));
    }

    @Override
    public void onSource(int ch, String text) {
        if (!wanted(ch)) return;
        turns.source(ch, text, SystemClock.elapsedRealtime());
        ui.onLive(ch, turns.liveSource(ch), turns.liveTranslation(ch));
    }

    @Override
    public void onTranslation(int ch, String text) {
        if (!wanted(ch)) return;
        turns.translation(ch, text, SystemClock.elapsedRealtime());
        ui.onLive(ch, turns.liveSource(ch), turns.liveTranslation(ch));
    }

    @Override
    public void onAudio(int ch, byte[] pcm) {
        if (wanted(ch)) turns.audio(ch, pcm, Player.anyVoice(pcm), SystemClock.elapsedRealtime());
    }

    @Override
    public void onReady(int ch) {
        connected = true;
        ui.onState();
    }

    @Override
    public void onFatal(String message) {
        stop();
        disconnect();
        ui.onError(message);
    }

    // ---- microphone

    private final class Mic extends Thread {
        private volatile boolean on = true;
        private final LiveSession fa = sessions[Turns.FA], ko = sessions[Turns.KO];

        void quit() {
            on = false;
        }

        @SuppressLint("MissingPermission")
        @Override
        public void run() {
            AudioRecord rec = null;
            NoiseSuppressor ns = null;
            AcousticEchoCanceler aec = null;
            AutomaticGainControl agc = null;
            try {
                int min = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
                rec = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
                        AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, 32000));
                if (rec.getState() != AudioRecord.STATE_INITIALIZED) throw new IllegalStateException();
                int id = rec.getAudioSessionId();
                if (NoiseSuppressor.isAvailable() && (ns = NoiseSuppressor.create(id)) != null) ns.setEnabled(true);
                if (AcousticEchoCanceler.isAvailable() && (aec = AcousticEchoCanceler.create(id)) != null) aec.setEnabled(true);
                if (AutomaticGainControl.isAvailable() && (agc = AutomaticGainControl.create(id)) != null) agc.setEnabled(true);
                rec.startRecording();
                byte[] buf = new byte[3200];               // 100 ms
                double floor = 200;
                int loud = 0;
                while (on) {
                    int n = rec.read(buf, 0, buf.length);
                    if (n < 0) throw new IllegalStateException();
                    if (n == 0) continue;
                    long now = SystemClock.elapsedRealtime();
                    boolean silence = draining || player.busy() || now < muteUntil;
                    double sq = 0;
                    for (int i = 0; i + 1 < n; i += 2) {
                        double v = (short) ((buf[i] & 0xff) | (buf[i + 1] << 8));
                        sq += v * v;
                    }
                    double rms = Math.sqrt(sq / (n / 2.0));
                    if (silence) {
                        java.util.Arrays.fill(buf, 0, n, (byte) 0);
                        loud = 0;
                    } else if (rms > Math.max(floor * 2.5, 300)) {
                        lastVoice = now;
                        if (++loud >= 2) main.post(() -> heard = true);
                        if (loud > 150) floor = rms;          // 15 s without a break: it is background noise
                    } else {
                        loud = 0;
                        floor = rms < floor ? rms : floor * 0.95 + rms * 0.05;
                    }
                    if (!silence) {
                        synchronized (micAudio) {
                            if (micAudio.size() > 60 * 32000) {          // keep the last 30 s
                                byte[] keep = micAudio.toByteArray();
                                micAudio.reset();
                                micAudio.write(keep, keep.length - 30 * 32000, 30 * 32000);
                            }
                            micAudio.write(buf, 0, n);
                        }
                    }
                    if (mode != FROM_KO) ko.send(buf, n);    // to-Korean session hears Persian
                    if (mode != FROM_FA) fa.send(buf, n);
                    float level = silence ? 0f : (float) Math.min(1.0, Math.sqrt(rms / 6000.0));
                    main.post(() -> {
                        if (on) ui.onLevel(level);
                    });
                }
            } catch (Exception e) {
                main.post(() -> {
                    if (!on) return;
                    Engine.this.stop();
                    ui.onError("میکروفون باز نشد؛ برنامهٔ دیگری از آن استفاده می‌کند؟");
                });
            } finally {
                if (ns != null) ns.release();
                if (aec != null) aec.release();
                if (agc != null) agc.release();
                if (rec != null) rec.release();
            }
        }
    }
}
