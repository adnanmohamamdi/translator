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

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;

/**
 * Continuous listening for the auto conversation mode: the microphone stays open the whole time
 * (no restarts, no beeps, nothing is cut). Speech is split into chunks at short pauses, so
 * translation can start while the person is still talking, and a longer pause marks the end of
 * the speaker's turn.
 *
 * Noise handling: system NoiseSuppressor/AcousticEchoCanceler/AutomaticGainControl, a high-pass
 * filter against rumble, and an adaptive noise floor so only the near speaker opens the gate.
 */
final class VoiceSegmenter {

    interface Listener {
        void onLevel(float level);
        void onSpeechStart();
        void onChunk(byte[] pcm16k);
        void onLongSilence();
    }

    static final int RATE = 16000;
    private static final int FRAME = 320;            // 20 ms
    private static final int PREROLL_FRAMES = 15;    // 300 ms kept before speech starts
    private static final int MAX_CHUNK_MS = 25000;

    private final int chunkSilenceMs;
    private final int turnSilenceMs;
    private final Listener l;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean running;
    private volatile boolean paused;
    private volatile boolean resetRequested;

    VoiceSegmenter(int chunkSilenceMs, int turnSilenceMs, Listener l) {
        this.chunkSilenceMs = chunkSilenceMs;
        this.turnSilenceMs = turnSilenceMs;
        this.l = l;
    }

    void start() {
        running = true;
        Thread t = new Thread(this::loop, "pol-segmenter");
        t.setPriority(Thread.MAX_PRIORITY);
        t.start();
    }

    void stop() {
        running = false;
    }

    /** Ignore the microphone (e.g. while the phone reads a translation aloud). */
    void setPaused(boolean p) {
        paused = p;
        if (p) resetRequested = true;
    }

    boolean isRunning() {
        return running;
    }

    @SuppressLint("MissingPermission")
    private void loop() {
        AudioRecord rec = null;
        NoiseSuppressor ns = null;
        AcousticEchoCanceler aec = null;
        AutomaticGainControl agc = null;
        try {
            int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            rec = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, RATE * 2));
            int sid = rec.getAudioSessionId();
            if (NoiseSuppressor.isAvailable()) {
                ns = NoiseSuppressor.create(sid);
                if (ns != null) ns.setEnabled(true);
            }
            if (AcousticEchoCanceler.isAvailable()) {
                aec = AcousticEchoCanceler.create(sid);
                if (aec != null) aec.setEnabled(true);
            }
            if (AutomaticGainControl.isAvailable()) {
                agc = AutomaticGainControl.create(sid);
                if (agc != null) agc.setEnabled(true);
            }
            rec.startRecording();

            short[] buf = new short[FRAME];
            byte[] bytes = new byte[FRAME * 2];
            ArrayDeque<byte[]> preroll = new ArrayDeque<>();
            ByteArrayOutputStream cur = null;
            float prevX = 0f, prevY = 0f;
            float floor = 300f;
            boolean inSpeech = false;
            int voiceRun = 0;
            int voicedFrames = 0;
            long lastVoice = System.currentTimeMillis();
            boolean longSilenceSent = true;
            long lastLevelPost = 0;

            while (running) {
                int n = rec.read(buf, 0, FRAME);
                if (n <= 0) continue;
                long now = System.currentTimeMillis();

                if (resetRequested) {
                    resetRequested = false;
                    inSpeech = false;
                    cur = null;
                    voiceRun = 0;
                    preroll.clear();
                }
                if (paused) {
                    lastVoice = now;          // the pause doesn't count as silence of the speaker
                    continue;
                }

                double sum = 0;
                for (int i = 0; i < n; i++) {
                    float x = buf[i];
                    float y = 0.97f * (prevY + x - prevX);    // ~80 Hz high-pass
                    prevX = x;
                    prevY = y;
                    short v = clamp(y);
                    buf[i] = v;
                    sum += (double) y * y;
                    bytes[2 * i] = (byte) (v & 0xff);
                    bytes[2 * i + 1] = (byte) ((v >> 8) & 0xff);
                }
                float rms = (float) Math.sqrt(sum / n);
                if (rms < floor * 1.6f) floor = floor * 0.95f + rms * 0.05f;
                else floor = floor * 1.0003f;
                if (floor < 60f) floor = 60f;
                boolean voice = rms > floor * 2.2f && rms > 220f;

                byte[] frame = new byte[n * 2];
                System.arraycopy(bytes, 0, frame, 0, n * 2);

                if (!inSpeech) {
                    preroll.addLast(frame);
                    while (preroll.size() > PREROLL_FRAMES) preroll.removeFirst();
                    voiceRun = voice ? voiceRun + 1 : 0;
                    if (voiceRun >= 3) {                     // 60 ms of voice: speech started
                        inSpeech = true;
                        voicedFrames = voiceRun;
                        cur = new ByteArrayOutputStream();
                        for (byte[] f : preroll) cur.write(f, 0, f.length);
                        preroll.clear();
                        lastVoice = now;
                        longSilenceSent = false;
                        main.post(l::onSpeechStart);
                    } else if (!longSilenceSent && now - lastVoice >= turnSilenceMs) {
                        longSilenceSent = true;
                        main.post(l::onLongSilence);
                    }
                } else {
                    cur.write(frame, 0, frame.length);
                    if (voice) {
                        lastVoice = now;
                        voicedFrames++;
                    }
                    boolean pauseEnd = now - lastVoice >= chunkSilenceMs;
                    boolean tooLong = cur.size() >= RATE * 2 * MAX_CHUNK_MS / 1000;
                    if (pauseEnd || tooLong) {
                        final byte[] pcm = cur.toByteArray();
                        boolean enough = voicedFrames >= 12;  // ≥ 240 ms of real voice
                        inSpeech = false;
                        cur = null;
                        voiceRun = 0;
                        if (enough) main.post(() -> l.onChunk(pcm));
                        if (tooLong) lastVoice = now;
                    }
                }

                if (now - lastLevelPost > 50) {
                    lastLevelPost = now;
                    final float level = voice ? Math.min(1f, rms / 3500f) : Math.min(0.12f, rms / 3500f);
                    main.post(() -> l.onLevel(level));
                }
            }
        } catch (Exception e) {
            running = false;
        } finally {
            running = false;
            if (rec != null) {
                try {
                    rec.stop();
                } catch (Exception ignored) {
                }
                rec.release();
            }
            if (ns != null) ns.release();
            if (aec != null) aec.release();
            if (agc != null) agc.release();
        }
    }

    private static short clamp(float v) {
        if (v > 32767f) return 32767;
        if (v < -32768f) return -32768;
        return (short) v;
    }

    /** 16 kHz mono 16-bit PCM → WAV file bytes. */
    static byte[] wav(byte[] pcm) {
        ByteBuffer b = ByteBuffer.allocate(44 + pcm.length).order(ByteOrder.LITTLE_ENDIAN);
        b.put("RIFF".getBytes(StandardCharsets.US_ASCII));
        b.putInt(36 + pcm.length);
        b.put("WAVE".getBytes(StandardCharsets.US_ASCII));
        b.put("fmt ".getBytes(StandardCharsets.US_ASCII));
        b.putInt(16);
        b.putShort((short) 1);
        b.putShort((short) 1);
        b.putInt(RATE);
        b.putInt(RATE * 2);
        b.putShort((short) 2);
        b.putShort((short) 16);
        b.put("data".getBytes(StandardCharsets.US_ASCII));
        b.putInt(pcm.length);
        b.put(pcm);
        return b.array();
    }
}
