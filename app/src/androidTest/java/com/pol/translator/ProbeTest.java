package com.pol.translator;

import android.Manifest;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

@RunWith(AndroidJUnit4.class)
public class ProbeTest {
    @Test
    public void probe() throws Exception {
        android.app.Instrumentation ins = InstrumentationRegistry.getInstrumentation();
        Context ctx = ins.getTargetContext();
        ins.getUiAutomation().grantRuntimePermission(ctx.getPackageName(), Manifest.permission.RECORD_AUDIO);
        File dir = ctx.getExternalFilesDir(null);
        StringBuilder log = new StringBuilder();
        List<ComponentName> services = new ArrayList<>();
        for (ResolveInfo r : ctx.getPackageManager().queryIntentServices(new Intent("android.speech.RecognitionService"), 0)) {
            ComponentName c = new ComponentName(r.serviceInfo.packageName, r.serviceInfo.name);
            log.append("service ").append(c.flattenToShortString()).append('\n');
            if (!c.getPackageName().contains("pol.translator")) services.add(c);
        }
        File[] clips = dir.listFiles((d, n) -> n.endsWith(".pcm"));
        if (clips == null) clips = new File[0];
        Arrays.sort(clips);
        for (ComponentName c : services) {
            int k = 0;
            for (File f : clips) {
                if (k++ >= 12) break;
                for (String lang : new String[]{"fa-IR", "ko-KR"}) {
                    byte[] pcm = Files.readAllBytes(f.toPath());
                    CountDownLatch done = new CountDownLatch(1);
                    StringBuilder out = new StringBuilder();
                    long t0 = SystemClock.elapsedRealtime();
                    SpeechRecognizer[] sr = {null};
                    ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
                    ins.runOnMainSync(() -> {
                        sr[0] = SpeechRecognizer.createSpeechRecognizer(ctx, c);
                        sr[0].setRecognitionListener(new RecognitionListener() {
                            public void onReadyForSpeech(Bundle b) { out.append("[ready]"); }
                            public void onBeginningOfSpeech() { out.append("[begin]"); }
                            public void onRmsChanged(float v) { }
                            public void onBufferReceived(byte[] b) { }
                            public void onEndOfSpeech() { out.append("[end]"); }
                            public void onEvent(int i, Bundle b) { }
                            public void onPartialResults(Bundle b) { }
                            public void onError(int e) { out.append("ERROR ").append(e); done.countDown(); }
                            public void onResults(Bundle b) {
                                out.append(b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)).append(" conf=")
                                        .append(Arrays.toString(b.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)));
                                done.countDown();
                            }
                        });
                        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
                                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pipe[0])
                                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, android.media.AudioFormat.ENCODING_PCM_16BIT)
                                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, 16000);
                        sr[0].startListening(i);
                    });
                    new Thread(() -> {
                        try (FileOutputStream o = new ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])) {
                            o.write(pcm);
                            o.write(new byte[32000]);
                        } catch (Exception ignored) {
                        }
                    }).start();
                    boolean ok = done.await(25, TimeUnit.SECONDS);
                    log.append(c.getPackageName()).append(' ').append(f.getName()).append(' ').append(lang).append(' ')
                            .append(pcm.length / 32000.0).append("s ").append(SystemClock.elapsedRealtime() - t0).append("ms ")
                            .append(ok ? "" : "TIMEOUT ").append(out).append('\n');
                    ins.runOnMainSync(() -> sr[0].destroy());
                }
            }
        }
        try (FileOutputStream o = new FileOutputStream(new File(dir, "probe.txt"))) {
            o.write(log.toString().getBytes(StandardCharsets.UTF_8));
        }
    }
}
