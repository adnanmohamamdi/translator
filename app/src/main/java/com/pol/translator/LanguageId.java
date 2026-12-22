package com.pol.translator;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.FloatBuffer;
import java.util.Collections;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;

/**
 * Tells spoken Persian from spoken Korean by the sound alone, on the phone itself. The network is OpenAI's
 * Whisper encoder (MIT licence) with a small part of its own, trained for this app on hundreds of voices.
 */
final class LanguageId {
    /** The network hears five seconds at a time. */
    private static final int LENGTH = 80000;

    private final Context ctx;
    private OrtEnvironment env;
    private OrtSession session;

    LanguageId(Context ctx) {
        this.ctx = ctx;
    }

    /** Loads the network; takes a moment, so it is done before the first sentence. Not on the main thread. */
    synchronized void load() throws Exception {
        if (session != null) return;
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (InputStream in = ctx.getAssets().open("language_id.onnx")) {
            byte[] buf = new byte[1 << 16];
            for (int n; (n = in.read(buf)) > 0; ) b.write(buf, 0, n);
        }
        env = OrtEnvironment.getEnvironment();
        OrtSession.SessionOptions o = new OrtSession.SessionOptions();
        o.setIntraOpNumThreads(Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors() / 2)));
        session = env.createSession(b.toByteArray(), o);
        window(new float[LENGTH]);                              // the first run is the slowest
    }

    /** @return above 0 for Persian, below 0 for Korean; the further from 0, the surer */
    synchronized float score(byte[] pcm) throws Exception {
        load();
        int n = pcm.length / 2;
        int windows = n <= LENGTH ? 1 : n <= 2 * LENGTH ? 2 : 3;
        float sum = 0;
        for (int w = 0; w < windows; w++) {
            int from = windows == 1 ? 0 : (int) ((long) (n - LENGTH) * w / (windows - 1));
            float[] x = new float[LENGTH];
            for (int i = 0; i < LENGTH && from + i < n; i++) {
                int at = 2 * (from + i);
                x[i] = (short) ((pcm[at] & 0xff) | (pcm[at + 1] << 8)) / 32768f;
            }
            sum += window(x);
        }
        return sum / windows;
    }

    private float window(float[] x) throws Exception {
        try (OnnxTensor in = OnnxTensor.createTensor(env, FloatBuffer.wrap(x), new long[]{1, LENGTH});
             OrtSession.Result out = session.run(Collections.singletonMap("pcm", in))) {
            return ((float[]) out.get(0).getValue())[0];
        }
    }
}
