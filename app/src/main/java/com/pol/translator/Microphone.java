package com.pol.translator;

import android.annotation.SuppressLint;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.NoiseSuppressor;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;

/** The open microphone, with the phone's noise suppression, in 20 ms frames on the main thread. */
final class Microphone implements AudioConversation.Mic {

    interface Sink {
        void onFrame(byte[] frame);
        void onBroken(String message);
    }

    /** Tests play a recording instead of the microphone. */
    static byte[] recording;

    private final Handler main = new Handler(Looper.getMainLooper());
    private Sink sink;
    private Reader reader;

    void connect(Sink s) {
        sink = s;
    }

    @Override
    public void open() {
        close();
        reader = new Reader();
        reader.start();
    }

    @Override
    public void close() {
        if (reader != null) reader.on = false;
        reader = null;
    }

    private final class Reader extends Thread {
        volatile boolean on = true;

        @SuppressLint("MissingPermission")
        @Override
        public void run() {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
            AudioRecord rec = null;
            NoiseSuppressor ns = null;
            AcousticEchoCanceler ec = null;
            try {
                if (recording != null) {
                    play();
                    return;
                }
                int min = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
                for (int i = 0; ; i++) {               // the last user of the microphone may need a moment
                    rec = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
                            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, 64000));
                    if (rec.getState() == AudioRecord.STATE_INITIALIZED) break;
                    rec.release();
                    if (i == 4) throw new IllegalStateException();
                    sleep(200);
                }
                int id = rec.getAudioSessionId();
                if (NoiseSuppressor.isAvailable() && (ns = NoiseSuppressor.create(id)) != null) ns.setEnabled(true);
                if (AcousticEchoCanceler.isAvailable() && (ec = AcousticEchoCanceler.create(id)) != null) ec.setEnabled(true);
                rec.startRecording();
                while (on) {
                    byte[] f = new byte[Segmenter.FRAME];
                    int n = 0;
                    while (on && n < f.length) {
                        int r = rec.read(f, n, f.length - n);
                        if (r < 0) throw new IllegalStateException();
                        n += r;
                    }
                    give(f);
                }
            } catch (Exception e) {
                main.post(() -> {
                    if (on) sink.onBroken("میکروفون باز نشد؛ شاید برنامهٔ دیگری از آن استفاده می‌کند.");
                });
            } finally {
                if (ns != null) ns.release();
                if (ec != null) ec.release();
                if (rec != null) rec.release();
            }
        }

        private void play() throws InterruptedException {
            byte[] all = recording;
            for (int at = 0; on; at += Segmenter.FRAME) {
                byte[] f = new byte[Segmenter.FRAME];
                if (at + f.length <= all.length) System.arraycopy(all, at, f, 0, f.length);
                give(f);
                sleep(20);
            }
        }

        private void give(byte[] f) {
            main.post(() -> {
                if (on) sink.onFrame(f);
            });
        }
    }
}
