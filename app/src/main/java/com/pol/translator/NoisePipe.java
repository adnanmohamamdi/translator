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
import android.os.ParcelFileDescriptor;

import java.io.IOException;
import java.io.OutputStream;

/**
 * Records the microphone itself, cleans the audio and streams it to the speech recognizer
 * (Android 13+, RecognizerIntent.EXTRA_AUDIO_SOURCE).
 *
 * Cleaning chain:
 *  1. hardware/system NoiseSuppressor + AcousticEchoCanceler + AutomaticGainControl (when the phone has them);
 *  2. high-pass filter that removes low rumble (traffic, wind, air conditioning);
 *  3. adaptive noise gate: learns the background noise level and turns down everything below the voice;
 *  4. own end-of-sentence detection, so a sentence is finished quickly after the speaker pauses.
 */
final class NoisePipe {

    interface Listener {
        void onLevel(float level);
        void onAutoEnd();
    }

    static final int RATE = 16000;

    private final int silenceMs;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean running;
    private ParcelFileDescriptor readSide;

    NoisePipe(int silenceMs, Listener listener) {
        this.silenceMs = silenceMs;
        this.listener = listener;
    }

    ParcelFileDescriptor start() throws IOException {
        ParcelFileDescriptor[] p = ParcelFileDescriptor.createPipe();
        readSide = p[0];
        final ParcelFileDescriptor writeSide = p[1];
        running = true;
        Thread t = new Thread(() -> loop(writeSide), "pol-audio");
        t.setPriority(Thread.MAX_PRIORITY);
        t.start();
        return readSide;
    }

    void stop() {
        running = false;
    }

    void closeRead() {
        try {
            if (readSide != null) readSide.close();
        } catch (IOException ignored) {
        }
        readSide = null;
    }

    @SuppressLint("MissingPermission")
    private void loop(ParcelFileDescriptor writeSide) {
        AudioRecord rec = null;
        NoiseSuppressor ns = null;
        AcousticEchoCanceler aec = null;
        AutomaticGainControl agc = null;
        OutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(writeSide);
        try {
            int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            rec = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, RATE));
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

            short[] buf = new short[320];              // 20 ms frames
            byte[] bytes = new byte[buf.length * 2];
            float prevX = 0f, prevY = 0f;
            float floor = 300f;                        // learned background noise level
            float gain = 1f;
            boolean heardSpeech = false;
            long startAt = System.currentTimeMillis();
            long lastVoice = startAt;
            long lastLevelPost = 0;

            while (running) {
                int n = rec.read(buf, 0, buf.length);
                if (n <= 0) continue;

                double sum = 0;
                for (int i = 0; i < n; i++) {
                    float x = buf[i];
                    float y = 0.97f * (prevY + x - prevX);   // ~80 Hz high-pass
                    prevX = x;
                    prevY = y;
                    buf[i] = clamp(y);
                    sum += (double) y * y;
                }
                float rms = (float) Math.sqrt(sum / n);

                if (rms < floor * 1.6f) floor = floor * 0.95f + rms * 0.05f;
                else floor = floor * 1.0005f;
                if (floor < 60f) floor = 60f;

                boolean voice = rms > floor * 2.5f && rms > 250f;
                float target = voice ? 1f : 0.15f;
                gain += (target - gain) * (voice ? 0.6f : 0.08f);

                for (int i = 0; i < n; i++) {
                    short v = clamp(buf[i] * gain);
                    bytes[2 * i] = (byte) (v & 0xff);
                    bytes[2 * i + 1] = (byte) ((v >> 8) & 0xff);
                }
                out.write(bytes, 0, n * 2);

                long now = System.currentTimeMillis();
                if (voice) {
                    heardSpeech = true;
                    lastVoice = now;
                }
                if (now - lastLevelPost > 50) {
                    lastLevelPost = now;
                    final float level = voice ? Math.min(1f, rms / 3500f) : Math.min(0.15f, rms / 3500f);
                    main.post(() -> listener.onLevel(level));
                }
                boolean end = (heardSpeech && now - lastVoice > silenceMs)
                        || (!heardSpeech && now - startAt > 8000)
                        || (now - startAt > 30000);
                if (end) {
                    main.post(listener::onAutoEnd);
                    break;
                }
            }
        } catch (Exception ignored) {
            // the recognizer reports the failure; SpeechEngine then falls back to standard mode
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
            try {
                out.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static short clamp(float v) {
        if (v > 32767f) return 32767;
        if (v < -32768f) return -32768;
        return (short) v;
    }
}
