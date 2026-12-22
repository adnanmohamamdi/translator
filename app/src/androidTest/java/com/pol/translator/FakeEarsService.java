package com.pol.translator;

import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognitionService;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;

import java.util.ArrayList;
import java.util.Arrays;

/** A speech service that "hears" a fixed conversation, with the quirks real ones have. */
public class FakeEarsService extends RecognitionService {
    private static int persian, korean;
    private final Handler h = new Handler(Looper.getMainLooper());

    private static Bundle words(String... w) {
        Bundle b = new Bundle();
        b.putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, new ArrayList<>(Arrays.asList(w)));
        return b;
    }

    private interface Step {
        void run() throws Exception;
    }

    private void in(long ms, Step s) {
        h.postDelayed(() -> {
            try {
                s.run();
            } catch (Exception ignored) {
            }
        }, ms);
    }

    @Override
    protected void onStartListening(Intent i, Callback c) {
        h.removeCallbacksAndMessages(null);
        android.os.ParcelFileDescriptor recording = i.getParcelableExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE);
        if (recording != null) {                                      // like Speech Services by Google
            boolean persianAsked = "fa-IR".equals(i.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE));
            new Thread(() -> {
                int bytes = 0;
                try (java.io.InputStream in = new android.os.ParcelFileDescriptor.AutoCloseInputStream(recording)) {
                    byte[] b = new byte[8192];
                    for (int n; (n = in.read(b)) > 0; ) bytes += n;
                } catch (Exception ignored) {
                }
                int all = bytes;
                in(200, () -> {
                    if (all < 48000) c.error(SpeechRecognizer.ERROR_NO_MATCH);
                    else c.results(words(persianAsked ? "میخوام ویزامو تمدید کنم چه مدارکی لازمه" : "외국인등록증하고 여권을 보여 주세요"));
                });
            }).start();
            return;
        }
        boolean fa = "fa-IR".equals(i.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE));
        int n = fa ? persian++ : korean++;
        in(50, () -> c.readyForSpeech(new Bundle()));
        if (n > 0) {                                                  // nobody says anything more
            in(2500, () -> c.error(SpeechRecognizer.ERROR_SPEECH_TIMEOUT));
            return;
        }
        in(200, c::beginningOfSpeech);
        in(400, () -> c.partialResults(words(fa ? "سلام وقت" : "네 안녕")));
        in(900, c::endOfSpeech);
        if (fa) in(1000, () -> c.results(words("سلام وقت بخیر", "سلام وقت بخیل")));
        else {                                                        // words only as partials, then an error
            in(1000, () -> c.partialResults(words("네 안녕하십니까 반갑습니다")));
            in(1200, () -> c.error(SpeechRecognizer.ERROR_NO_MATCH));
        }
    }

    @Override
    protected void onCancel(Callback c) {
        h.removeCallbacksAndMessages(null);
    }

    @Override
    protected void onStopListening(Callback c) { }
}
