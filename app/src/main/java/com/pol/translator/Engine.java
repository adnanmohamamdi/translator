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
        void onLevel(float level);
        void onError(String message);
    }

    private final Prefs prefs;
    private final Listener ui;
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

    Engine(Prefs prefs, Listener ui) {
        this.prefs = prefs;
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
    boolean connecting() { return running && !connected; }

    void start(int newMode) {
        stopMic();
        player.stop();
        turns.clear();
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
        ui.onTurn(t);
        if (mode != AUTO) {
            running = false;
            draining = false;
            stopMic();
            closeWhenIdle();
        }
        if (prefs.autoSpeak()) player.play(t.audio);
        ui.onState();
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
