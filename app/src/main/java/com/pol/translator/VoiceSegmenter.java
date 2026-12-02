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
 * Continuous listening: the microphone stays open the whole time (no restarts, nothing is cut).
 * Speech is split into pieces at short pauses (so translation starts while the person is still
 * talking) and a longer pause marks the end of the speaker's turn.
 *
 * Every speech frame also goes to an optional FrameSink (the offline recognizer) for live text.
 *
 * Noise handling: system NoiseSuppressor/AcousticEchoCanceler/AutomaticGainControl, a high-pass
 * filter against rumble, an adaptive noise floor (only the near speaker opens the gate) and a
 * software gain for quiet microphones.
 */
final class VoiceSegmenter {

    interface Listener {
        void onLevel(float level);
        void onSpeechStart();
        /** A finished piece of speech (id matches FrameSink.endPiece). */
        void onChunk(int id, byte[] pcm16k);
        /** Speech started but was too short to be a word (cough, click). */
        void onDiscarded();
        void onLongSilence();
        void onMicError(String message);
    }

    /** Receives speech audio on the audio thread; must not block. */
    interface FrameSink {
        void feed(byte[] frame);
        void endPiece(int id);
        void reset();
    }

    static final int RATE = 16000;
    private static final int FRAME = 320;            // 20 ms
    private static final int PREROLL_FRAMES = 15;    // 300 ms kept before speech starts
    private static final int MAX_CHUNK_MS = 20000;

    private final int chunkSilenceMs;
    private final int turnSilenceMs;
    private final Listener l;
    private final FrameSink sink;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean running;
    private volatile boolean paused;
    private volatile boolean resetRequested;
    private volatile boolean flushRequested;
    private int nextId = 1;

    VoiceSegmenter(int chunkSilenceMs, int turnSilenceMs, FrameSink sink, Listener l) {
        this.chunkSilenceMs = chunkSilenceMs;
        this.turnSilenceMs = turnSilenceMs;
        this.sink = sink;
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

    /** Send what has been heard so far right now, then report the end of the turn. */
    void flush() {
        flushRequested = true;
    }

    boolean isRunning() {
        return running;
    }

    /** Microphone level 0..1 on a log scale (so quiet microphones still show movement). */
    static float levelOf(float rms) {
        if (rms < 1f) return 0f;
        float db = (float) (20.0 * Math.log10(rms));     // 20 dB ≈ silence … 75 dB ≈ loud speech
        return Math.max(0f, Math.min(1f, (db - 25f) / 50f));
    }

    @SuppressLint("MissingPermission")
    private void loop() {
        AudioRecord rec = null;
        NoiseSuppressor ns = null;
        AcousticEchoCanceler aec = null;
        AutomaticGainControl agc = null;
        try {
            int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            // The mic may still be held for a moment by another service: try a few times.
            for (int attempt = 0; attempt < 6 && running; attempt++) {
                try {
                    rec = new AudioRecord(attempt < 3 ? MediaRecorder.AudioSource.VOICE_RECOGNITION : MediaRecorder.AudioSource.MIC,
                            RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, RATE * 4));
                    if (rec.getState() == AudioRecord.STATE_INITIALIZED) break;
                } catch (Exception ignored) {
                }
                if (rec != null) {
                    rec.release();
                    rec = null;
                }
                Thread.sleep(400);
            }
            if (rec == null) {
                main.post(() -> l.onMicError("میکروفون در دسترس نیست (برنامهٔ دیگری از آن استفاده می‌کند یا اجازهٔ میکروفون داده نشده)"));
                running = false;
                return;
            }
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
            if (rec.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                main.post(() -> l.onMicError("ضبط صدا شروع نشد؛ برنامه‌های دیگری که از میکروفون استفاده می‌کنند را ببندید"));
                running = false;
                return;
            }

            short[] buf = new short[FRAME];
            ArrayDeque<byte[]> preroll = new ArrayDeque<>();
            ByteArrayOutputStream cur = null;
            float prevX = 0f, prevY = 0f;
            float floor = 150f;
            float peak = 2000f;                // recent speech peak, for the software gain
            boolean inSpeech = false;
            int voiceRun = 0;
            int voicedFrames = 0;
            int curId = 0;
            long lastVoice = System.currentTimeMillis();
            boolean longSilenceSent = true;
            long lastLevelPost = 0;

            while (running) {
                int n = rec.read(buf, 0, FRAME);
                if (n < 0) throw new IllegalStateException("AudioRecord.read " + n);
                if (n == 0) continue;
                long now = System.currentTimeMillis();

                if (resetRequested) {
                    resetRequested = false;
                    inSpeech = false;
                    cur = null;
                    voiceRun = 0;
                    preroll.clear();
                    if (sink != null) sink.reset();
                }
                if (flushRequested) {
                    flushRequested = false;
                    if (inSpeech && cur != null) {
                        final int id = curId;
                        if (sink != null) sink.endPiece(id);
                        if (voicedFrames >= 6) {
                            final byte[] pcm = cur.toByteArray();
                            main.post(() -> l.onChunk(id, pcm));
                        }
                    }
                    inSpeech = false;
                    cur = null;
                    voiceRun = 0;
                    preroll.clear();
                    longSilenceSent = true;
                    main.post(l::onLongSilence);   // posted after the piece, so it arrives in order
                    continue;
                }
                if (paused) {
                    lastVoice = now;          // the pause doesn't count as silence of the speaker
                    continue;
                }

                // High-pass filter + level.
                double sum = 0;
                for (int i = 0; i < n; i++) {
                    float x = buf[i];
                    float y = 0.97f * (prevY + x - prevX);    // ~80 Hz high-pass
                    prevX = x;
                    prevY = y;
                    buf[i] = clamp(y);
                    sum += (double) y * y;
                }
                float rms = (float) Math.sqrt(sum / n);
                if (rms < floor * 1.6f) floor = floor * 0.95f + rms * 0.05f;
                else floor = floor * 1.0003f;
                if (floor < 8f) floor = 8f;
                // Voice: clearly above the room's noise. The absolute minimum is low so quiet mics still work.
                boolean voice = rms > floor * 2.5f && rms > 60f;
                if (voice) peak = Math.max(peak * 0.995f, rms * 3f);

                // Software gain for quiet microphones (recognizers like a healthy level).
                float gain = Math.max(1f, Math.min(12f, 9000f / Math.max(peak, 1f)));
                byte[] frame = new byte[n * 2];
                for (int i = 0; i < n; i++) {
                    short v = clamp(buf[i] * gain);
                    frame[2 * i] = (byte) (v & 0xff);
                    frame[2 * i + 1] = (byte) ((v >> 8) & 0xff);
                }

                if (!inSpeech) {
                    preroll.addLast(frame);
                    while (preroll.size() > PREROLL_FRAMES) preroll.removeFirst();
                    voiceRun = voice ? voiceRun + 1 : 0;
                    if (voiceRun >= 3) {                     // 60 ms of voice: speech started
                        inSpeech = true;
                        voicedFrames = voiceRun;
                        curId = nextId++;
                        cur = new ByteArrayOutputStream();
                        for (byte[] f : preroll) {
                            cur.write(f, 0, f.length);
                            if (sink != null) sink.feed(f);
                        }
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
                    if (sink != null) sink.feed(frame);
                    if (voice) {
                        lastVoice = now;
                        voicedFrames++;
                    }
                    boolean pauseEnd = now - lastVoice >= chunkSilenceMs;
                    boolean tooLong = cur.size() >= RATE * 2 * MAX_CHUNK_MS / 1000;
                    if (pauseEnd || tooLong) {
                        final byte[] pcm = cur.toByteArray();
                        final int id = curId;
                        boolean enough = voicedFrames >= 10;  // ≥ 200 ms of real voice
                        inSpeech = false;
                        cur = null;
                        voiceRun = 0;
                        if (sink != null) sink.endPiece(id);
                        if (enough) main.post(() -> l.onChunk(id, pcm));
                        else main.post(l::onDiscarded);
                        if (tooLong) lastVoice = now;
                    }
                }

                if (now - lastLevelPost > 50) {
                    lastLevelPost = now;
                    final float level = levelOf(rms);
                    main.post(() -> l.onLevel(level));
                }
            }
        } catch (Exception e) {
            final String m = e.toString();
            if (running) main.post(() -> l.onMicError("خطای میکروفون: " + m));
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
