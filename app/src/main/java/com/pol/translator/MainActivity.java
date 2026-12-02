package com.pol.translator;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognizerIntent;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;

public class MainActivity extends Activity implements SpeechEngine.Listener, TextToSpeech.OnInitListener {

    static final int BG = 0xFF0E141B, SURF = 0xFF17212B, BORDER = 0xFF2A3744,
            TEXT = 0xFFF1F5F9, MUTED = 0xFF9FB0C0, SOFT = 0xFFCBD5E1,
            AMBER = 0xFFF5A524, AMBER_BG = 0xFF2A1F0B, AMBER_TXT = 0xFFF7C46A, AMBER_DARK = 0xFF1A1206,
            BLUE = 0xFF5AA9FF, BLUE_BG = 0xFF0D2238, BLUE_TXT = 0xFF9CC9FF, BLUE_DARK = 0xFF06121F,
            GREEN = 0xFF4ADE80, NAV = 0xFF121B24;

    private static final int REQ_MIC = 7;
    private static final int REQ_VOICE = 8;
    private static final String OUT_HINT = "ترجمه اینجا نمایش داده می‌شود";

    interface BoolSetter {
        void set(boolean v);
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private Prefs prefs;
    private TranslationEngine tr;
    private SpeechEngine speech;
    private TextToSpeech tts;
    private boolean ttsReady;
    private Lang pendingLang;
    private Lang compatLang = Lang.FA;

    // auto conversation mode
    private static final class Turn {
        Lang lang;
        final StringBuilder text = new StringBuilder();
        TextView[] views;
        String bestFor;
        String best;
        String bestEn;
        boolean bestIsLlm;
        boolean finished;
        final java.util.ArrayList<Piece> pieces = new java.util.ArrayList<>();
    }

    private boolean autoMode;
    private boolean pendingAuto;
    private boolean ttsBusy;
    private Turn turn;
    private Lang lastTurnLang;
    private TextView btnAuto;
    private VoiceSegmenter segmenter;      // Gemini-based continuous listening
    private int pendingChunks;
    private boolean turnEndPending;
    private boolean geminiErrorShown;
    private Lang forcedLang;               // manual button with Gemini: language is known
    private boolean pendingIsTest;
    private final Runnable turnEndRun = () -> guard(this::endTurnByPause);
    private final Runnable listenAutoRun = this::listenAuto;
    private Switch compatSwitch;
    private TextView apiResult;
    private EditText baseInput, gemKeyInput, gemModelInput;
    private int partialSeq = 0;

    private final View[] screens = new View[4];
    private final TextView[] navItems = new TextView[4];

    // conversation
    private ScrollView msgScroll;
    private LinearLayout msgList;
    private TextView emptyHint, statusText, chipMode, chipNoise, chipTone, textTone;
    private Switch toneSwitch;
    private LinearLayout liveBubble;
    private TextView liveOrig, liveTrans, liveEn;
    private TextView faceBottomEn, textOutEn, diagLog;
    private LevelView level;
    private TextView btnFa, btnKo;

    // face to face
    private TextView faceTopMain, faceTopSub, faceBottomMain, faceBottomSub, faceBtnKo, faceBtnFa;
    private LevelView faceLevel;

    // text
    private Lang textFrom = Lang.FA;
    private EditText textInput;
    private TextView textOutput, textOutLabel, textDir;
    private final Runnable textRun = this::quickText;

    // settings
    private final TextView[] modeBtns = new TextView[3];
    private TextView modeDesc, modelStatus;
    private EditText keyInput, modelInput;

    // ------------------------------------------------------------------ lifecycle

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = new Prefs(this);
        installCrashRecorder();
        tr = new TranslationEngine(prefs);
        speech = new SpeechEngine(this, prefs, this);
        tts = new TextToSpeech(this, this);

        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(NAV);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);

        FrameLayout content = new FrameLayout(this);
        root.addView(content, new LinearLayout.LayoutParams(-1, 0, 1f));
        screens[0] = buildConversation();
        screens[1] = buildFace();
        screens[2] = buildText();
        screens[3] = buildSettings();
        for (View s : screens) content.addView(s, new FrameLayout.LayoutParams(-1, -1));
        root.addView(buildNav(), new LinearLayout.LayoutParams(-1, dp(64)));

        setContentView(root);
        show(0);
        showLastCrash();
        downloadModels();
        prepareVosk(false);
        if (false && !speech.available()) {
            setStatus("سرویس تشخیص گفتار پیدا نشد؛ برنامهٔ Google را نصب یا به‌روز کنید", false);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (autoMode) stopAuto();
        if (speech.isActive()) {
            speech.cancel();
            onIdle();
        }
        if (tts != null) tts.stop();
    }

    @Override
    protected void onDestroy() {
        speech.destroy();
        if (tts != null) tts.shutdown();
        tr.close();
        super.onDestroy();
    }

    @Override
    public void onInit(int status) {
        ttsReady = status == TextToSpeech.SUCCESS;
        if (ttsReady) {
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override
                public void onStart(String utteranceId) {
                }

                @Override
                public void onDone(String utteranceId) {
                    main.post(() -> guard(MainActivity.this::onTtsDone));
                }

                @Override
                public void onError(String utteranceId) {
                    main.post(() -> guard(MainActivity.this::onTtsDone));
                }
            });
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_MIC) return;
        boolean ok = grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;
        if (ok && pendingAuto) {
            pendingAuto = false;
            startAuto();
        } else if (ok && pendingLang != null) {
            if (pendingIsTest) speech.start(pendingLang);
            else onMic(pendingLang);
        } else {
            toast("بدون اجازهٔ میکروفون، ترجمهٔ صوتی ممکن نیست");
        }
        pendingLang = null;
        pendingIsTest = false;
    }

    // ------------------------------------------------------------------ speech flow

    private boolean geminiReady() {
        return prefs.useGemini() && !prefs.geminiKey().isEmpty();
    }

    private void onMic(Lang l) {
        if (VoskModels.ready(l) || geminiReady()) {
            // Same route as the auto mode (offline live text + online accuracy), but the language is known.
            if (autoMode && forcedLang == l) {          // second tap: finish now
                if (segmenter != null && !ttsBusy) {
                    setStatus("در حال ترجمه…", true);
                    segmenter.flush();                   // sends the last words, then ends the turn
                } else {
                    stopAuto();
                }
                return;
            }
            if (autoMode) stopAuto();
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                pendingLang = l;
                requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
                return;
            }
            forcedLang = l;
            startAuto();
            return;
        }
        if (autoMode) stopAuto();
        if (prefs.compatVoice()) {
            startCompat(l);
            return;
        }
        if (speech.isActive()) {
            if (speech.lang() == l) {
                speech.stop();
                return;
            }
            speech.cancel();
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingLang = l;
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
            return;
        }
        if (tts != null) tts.stop();
        speech.start(l);
    }

    @Override
    public void onNeedCompat(Lang l) {
        if (autoMode) {
            stopAuto();
            toast("گفتگوی خودکار با سرویس گفتار این گوشی کار نکرد؛ از دکمه‌های «فارسی» و «한국어» استفاده کنید");
            return;
        }
        prefs.setCompatVoice(true);
        if (compatSwitch != null) compatSwitch.setChecked(true);
        setStatus("تشخیص گفتار داخل اپ روی این گوشی جواب نداد؛ «حالت سازگار» فعال شد", false);
        toast("تشخیص گفتار داخل اپ روی این گوشی جواب نداد؛ «حالت سازگار» فعال شد. دکمه را دوباره بزنید (پنجرهٔ صوتی گوگل باز می‌شود).");
    }

    /** Google's own voice-input window: works on every phone with the Google app. */
    private void startCompat(Lang l) {
        compatLang = l;
        if (tts != null) tts.stop();
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, l.tag);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, l.tag);
        i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
        i.putExtra(RecognizerIntent.EXTRA_PROMPT, l == Lang.KO ? "말씀하세요" : "صحبت کنید");
        try {
            startActivityForResult(i, REQ_VOICE);
        } catch (ActivityNotFoundException e) {
            toast("برای تشخیص گفتار، برنامهٔ Google را از Play Store نصب یا به‌روز کنید");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_VOICE) return;
        if (resultCode == RESULT_OK && data != null) {
            ArrayList<String> r = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            if (r != null && !r.isEmpty() && r.get(0) != null && !r.get(0).trim().isEmpty()) {
                onFinal(compatLang, r.get(0).trim());
                return;
            }
        }
        toast("صدایی دریافت نشد");
    }

    @Override
    public void onListening(Lang l) {
        if (autoMode) {
            setMicUi(null);
            setStatus(turn == null
                    ? "گفتگوی خودکار: گوش می‌دهم… هر کس شروع کند، زبانش خودکار تشخیص داده می‌شود"
                    : "گوش می‌دهم… (" + turn.lang.label + " ادامه دهد یا طرف مقابل جواب بدهد)", true);
            level.setColor(GREEN);
            faceLevel.setColor(GREEN);
            return;
        }
        boolean ko = l == Lang.KO;
        setMicUi(l);
        liveOrig.setText("");
        liveOrig.setTextColor(ko ? BLUE_TXT : AMBER_TXT);
        liveTrans.setText("");
        setEn(liveEn, "");
        liveBubble.setBackground(round(ko ? 0xFF0B1A2B : 0xFF17130B, 18, ko ? 0xFF2F5A8A : 0xFF6B4A12));
        liveBubble.setVisibility(View.VISIBLE);
        level.setColor(ko ? BLUE : AMBER);
        faceLevel.setColor(ko ? BLUE : AMBER);
        setStatus("در حال شنیدن (" + l.label + ")… برای پایان، دوباره بزنید", true);
    }

    @Override
    public void onPartial(final Lang l0, final String text) {
        if (autoMode) {
            guard(() -> autoPartial(text));
            return;
        }
        final Lang l = l0;
        liveOrig.setText(text);
        updateFace(l, text, null);
        final int seq = ++partialSeq;
        tr.translateQuick(text, l, new TranslationEngine.Callback() {
            @Override
            public void onResult(String r, String en, boolean llm) {
                if (seq != partialSeq) return;
                liveTrans.setText(r);
                setEn(liveEn, en);
                updateFace(l, text, r, en);
            }

            @Override
            public void onError(String m) {
            }
        });
    }

    @Override
    public void onFinal(final Lang l, final String text) {
        if (autoMode) {
            guard(() -> autoSegment(text, speech.lastDetected(), l));
            return;
        }
        partialSeq++;
        liveBubble.setVisibility(View.GONE);
        final TextView[] v = addBubble(l, text);
        updateFace(l, text, null);
        setStatus("در حال ترجمه…", true);
        tr.translateFinal(text, l, false, new TranslationEngine.Callback() {
            @Override
            public void onResult(String r, String en, boolean llm) {
                v[0].setText(r);
                setEn(v[3], en);
                v[1].setText(l.label + (llm ? "  ·  ترجمهٔ دقیق" : "  ·  ترجمهٔ آفلاین"));
                tr.addHistory(l, text);
                updateFace(l, text, r, en);
                scrollDown();
                setStatus("آماده", true);
                if (prefs.autoSpeak()) speak(r, l.other());
            }

            @Override
            public void onError(String m) {
                v[0].setText("(ترجمه انجام نشد)");
                setStatus(m, false);
            }
        });
    }

    @Override
    public void onLevel(float f) {
        level.push(f);
        faceLevel.push(f);
    }

    @Override
    public void onIdle() {
        setMicUi(null);
        liveBubble.setVisibility(View.GONE);
        level.clear();
        faceLevel.clear();
        if (statusText.getText().toString().startsWith("در حال شنیدن")) setStatus("آماده", true);
        if (autoMode) {
            setMicUi(null);
            main.removeCallbacks(listenAutoRun);
            if (!ttsBusy) main.postDelayed(listenAutoRun, 300);
        }
    }

    @Override
    public void onMessage(String message) {
        toast(message);
    }

    // ------------------------------------------------------------------ error capture

    private static String stack(Throwable t) {
        StringWriter sw = new StringWriter();
        t.printStackTrace(new PrintWriter(sw));
        String st = sw.toString();
        return st.length() > 3000 ? st.substring(0, 3000) : st;
    }

    /** Records an uncaught crash so it can be shown (and sent) on the next start. */
    private void installCrashRecorder() {
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        final Prefs p = prefs;
        Thread.setDefaultUncaughtExceptionHandler((th, ex) -> {
            try {
                p.setLastCrash("برنامه بسته شد · " + th.getName() + "\n" + stack(ex));
            } catch (Throwable ignored) {
            }
            if (prev != null) prev.uncaughtException(th, ex);
        });
    }

    private void showLastCrash() {
        final String c = prefs.lastCrash();
        if (c.isEmpty()) return;
        prefs.setLastCrash("");
        new AlertDialog.Builder(this)
                .setTitle("گزارش خطا")
                .setMessage("دفعهٔ قبل خطایی رخ داد. لطفاً از این پیام عکس بگیرید یا «کپی» را بزنید و بفرستید تا رفع شود:\n\n" + c)
                .setPositiveButton("کپی", (d, w) -> copy(c))
                .setNegativeButton("بستن", null)
                .show();
    }

    /** Runs UI work; an unexpected error is recorded instead of closing the app. */
    private void guard(Runnable r) {
        try {
            r.run();
        } catch (Throwable t) {
            prefs.setLastCrash("خطا گرفته شد و برنامه ادامه داد\n" + stack(t));
            onDebug("خطای داخلی: " + t);
            setStatus("خطای داخلی (" + t.getClass().getSimpleName() + ") — برنامه ادامه می‌دهد", false);
        }
    }

    private boolean diagRunning;

    /** Checks every part and writes one report (to copy and send). */
    private void runFullDiagnostics() {
        if (diagRunning) return;
        if (autoMode) stopAuto();
        if (speech.isActive()) speech.cancel();
        speech.release();
        diagRunning = true;
        diagLog.setText("");
        final StringBuilder rep = new StringBuilder();
        rep.append("گوشی: ").append(android.os.Build.MANUFACTURER).append(' ').append(android.os.Build.MODEL)
                .append(" · Android API ").append(android.os.Build.VERSION.SDK_INT).append(" · نسخهٔ اپ ۲٫۰\n");
        rep.append("سرویس هوش مصنوعی: ").append(prefs.useGemini() ? "Gemini" : "Claude/GLM")
                .append(prefs.hasLlm() ? " (کلید وارد شده)" : " (بدون کلید)").append('\n');
        boolean micOk = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
        rep.append("اجازهٔ میکروفون: ").append(micOk ? "✓" : "✗ داده نشده").append('\n');
        rep.append("صدای کره‌ای (TTS): ").append(ttsState(Lang.KO)).append('\n');
        rep.append("صدای فارسی (TTS): ").append(ttsState(Lang.FA)).append('\n');
        rep.append("گفتار آفلاین (Vosk): ").append(VoskModels.status(this)).append('\n');
        rep.append("سرویس‌های گفتار گوشی: ").append(speech.allServices()).append('\n');
        final boolean micGranted = micOk;
        new Thread(() -> {
            final StringBuilder r2 = new StringBuilder(rep);
            if (micGranted) {
                // Mic first, with a clear countdown, so the test really hears speech.
                for (int i = 3; i >= 1; i--) {
                    post(r2, "آزمایش میکروفون تا " + i + " ثانیهٔ دیگر… آماده شوید که حرف بزنید");
                    sleep(1000);
                }
                post(r2, "الان با صدای معمولی حرف بزنید (۴ ثانیه)…");
                r2.append(micTest(android.media.MediaRecorder.AudioSource.VOICE_RECOGNITION, "منبع گفتار")).append('\n');
                post(r2, "دوباره حرف بزنید (منبع دوم، ۴ ثانیه)…");
                r2.append(micTest(android.media.MediaRecorder.AudioSource.MIC, "منبع میکروفون")).append('\n');
            }
            post(r2, "…در حال بررسی مدل‌ها و اینترنت");
            r2.append(tr.diagnoseOffline()).append('\n');
            post(r2, "…در حال بررسی هوش مصنوعی (تا ۳۰ ثانیه)");
            r2.append(tr.diagnoseAi()).append('\n');
            r2.append("پایان. «کپی گزارش» را بزنید و متن را بفرستید.");
            main.post(() -> {
                diagLog.setText(r2.toString());
                diagRunning = false;
            });
        }, "pol-diag").start();
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }

    private void post(final StringBuilder r, final String tail) {
        final String txt = r + tail;
        main.post(() -> diagLog.setText(txt));
    }

    private String ttsState(Lang l) {
        if (tts == null || !ttsReady) return "✗ موتور صدای گوشی آماده نیست";
        try {
            int r = tts.isLanguageAvailable(l.locale);
            if (r >= TextToSpeech.LANG_AVAILABLE) return "✓";
            if (r == TextToSpeech.LANG_MISSING_DATA) return "✗ نصب نشده (تنظیمات › خروجی متن به گفتار › نصب داده‌های صوتی)";
            return "✗ موتور صدای گوشی این زبان را ندارد";
        } catch (Exception e) {
            return "✗ " + e;
        }
    }

    /** Records 4 s from one source and reports level + whether Android silenced the app. */
    @android.annotation.SuppressLint("MissingPermission")
    private String micTest(int source, String name) {
        android.media.AudioRecord rec = null;
        try {
            int rate = 16000;
            int min = android.media.AudioRecord.getMinBufferSize(rate, android.media.AudioFormat.CHANNEL_IN_MONO,
                    android.media.AudioFormat.ENCODING_PCM_16BIT);
            rec = new android.media.AudioRecord(source, rate,
                    android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT, Math.max(min, rate * 2));
            if (rec.getState() != android.media.AudioRecord.STATE_INITIALIZED) return name + " ✗ باز نشد (برنامهٔ دیگری از میکروفون استفاده می‌کند؟)";
            rec.startRecording();
            if (rec.getRecordingState() != android.media.AudioRecord.RECORDSTATE_RECORDING) return name + " ✗ ضبط شروع نشد";
            short[] buf = new short[320];
            long end = System.currentTimeMillis() + 4000;
            double maxRms = 0, sumRms = 0;
            int frames = 0;
            boolean silenced = false;
            while (System.currentTimeMillis() < end) {
                int n = rec.read(buf, 0, buf.length);
                if (n <= 0) continue;
                double sq = 0;
                for (int i = 0; i < n; i++) sq += (double) buf[i] * buf[i];
                double rms = Math.sqrt(sq / n);
                maxRms = Math.max(maxRms, rms);
                sumRms += rms;
                frames++;
                if (frames == 50 && android.os.Build.VERSION.SDK_INT >= 29) silenced = isSilenced(rec.getAudioSessionId());
            }
            double avg = frames == 0 ? 0 : sumRms / frames;
            String verdict;
            if (silenced) verdict = "✗ اندروید صدای میکروفون را برای این اپ قطع کرده (برنامهٔ دیگری میکروفون را گرفته، یا دسترسی میکروفون در تنظیمات حریم خصوصی خاموش است)";
            else if (maxRms > 800) verdict = "✓ صدا خوب شنیده شد";
            else if (maxRms > 150) verdict = "⚠ صدا ضعیف است (اپ آن را تقویت می‌کند)";
            else verdict = "✗ تقریباً صدایی نیامد";
            return String.format(java.util.Locale.US, "%s: %s (بیشینه %.0f، میانگین %.0f)", name, verdict, maxRms, avg);
        } catch (Exception e) {
            return name + " ✗ " + e;
        } finally {
            if (rec != null) {
                try {
                    rec.stop();
                } catch (Exception ignored) {
                }
                rec.release();
            }
        }
    }

    @android.annotation.TargetApi(29)
    private boolean isSilenced(int session) {
        try {
            android.media.AudioManager am = (android.media.AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return false;
            for (android.media.AudioRecordingConfiguration c : am.getActiveRecordingConfigurations()) {
                if (c.getClientAudioSessionId() == session) return c.isClientSilenced();
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    @Override
    public void onDebug(String line) {
        if (diagLog == null) return;
        String cur = diagLog.getText().toString();
        String[] lines = (cur.isEmpty() ? line : cur + "\n" + line).split("\n");
        StringBuilder b = new StringBuilder();
        for (int i = Math.max(0, lines.length - 14); i < lines.length; i++) {
            if (b.length() > 0) b.append('\n');
            b.append(lines[i]);
        }
        diagLog.setText(b.toString());
    }

    private void runSpeechTest(Lang l) {
        if (autoMode) stopAuto();
        diagLog.setText("");
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            onDebug("اجازهٔ میکروفون داده نشده؛ درخواست می‌شود…");
            pendingLang = l;
            pendingIsTest = true;
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
            return;
        }
        if (tts != null) tts.stop();
        speech.start(l);
    }

    // ------------------------------------------------------------------ auto conversation mode

    private void toggleAuto() {
        if (autoMode) {
            stopAuto();
            return;
        }
        forcedLang = null;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingAuto = true;
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
            return;
        }
        startAuto();
    }

    private void startAuto() {
        if (speech.isActive()) speech.cancel();
        speech.release();   // free the microphone for continuous recording
        if (tts != null) tts.stop();
        autoMode = true;
        ttsBusy = false;
        turn = null;
        if (forcedLang == null) {
            btnAuto.setText("توقف");
            btnAuto.setBackground(ripple(round(GREEN, 22)));
            btnAuto.setTextColor(0xFF052E16);
        } else {
            setMicUi(forcedLang);
        }
        boolean offline = forcedLang == null ? VoskModels.ready() : VoskModels.ready(forcedLang);
        boolean online = geminiReady();
        if (offline || online) {
            startLive(offline, online);
        } else {
            if (VoskModels.busy()) toast("مدل‌های گفتار آفلاین هنوز در حال آماده‌سازی‌اند؛ کمی صبر کنید");
            else toast("برای گفتگو، در تنظیمات «مدل‌های گفتار آفلاین» را دانلود کنید (یا کلید Gemini وارد کنید)");
            if (forcedLang != null) {
                Lang l = forcedLang;
                stopAuto();
                speech.start(l);           // last resort: the phone's own speech service
            } else {
                listenAuto();
            }
        }
    }

    // ---- Live session: microphone always open.
    //  offline (Vosk): live words + instant offline translation, never waits for the network;
    //  online (Gemini): the same audio pieces are sent in parallel; a more accurate result replaces
    //  the offline one when it arrives in time. If the service is busy we simply stay offline.

    private static final class Piece {
        int id;
        Lang lang;
        String text = "";
        String tr = "";
        String en = "";
        boolean online;          // text/translation come from Gemini
        boolean onlinePending;
        Turn turn;
    }

    private VoskEngine vosk;
    private boolean liveOffline, liveOnline;
    private final java.util.HashMap<Integer, Piece> pieces = new java.util.HashMap<>();
    private long turnEndAt;
    private boolean onlineNoteShown;

    private void startLive(boolean offline, boolean online) {
        liveOffline = offline;
        liveOnline = online;
        pendingChunks = 0;
        turnEndPending = false;
        geminiErrorShown = false;
        pieces.clear();
        Lang expected = forcedLang != null ? forcedLang : Lang.FA;
        String how = offline ? (online ? "آفلاین + دقیق آنلاین" : "آفلاین") : "آنلاین (Gemini)";
        if (forcedLang == null) {
            level.setColor(GREEN);
            faceLevel.setColor(GREEN);
            setStatus("گفتگوی خودکار (" + how + "): گوش می‌دهم… هر دو نفر راحت صحبت کنید", true);
        } else {
            boolean ko = forcedLang == Lang.KO;
            level.setColor(ko ? BLUE : AMBER);
            faceLevel.setColor(ko ? BLUE : AMBER);
            setStatus("در حال شنیدن (" + forcedLang.label + "، " + how + ")… برای پایان ساکت بمانید یا دوباره بزنید", true);
        }
        if (offline) {
            vosk = new VoskEngine(new VoskEngine.Listener() {
                @Override
                public void onLivePartial(Lang lang, String text) {
                    guard(() -> livePartial(lang, text));
                }

                @Override
                public void onPiece(int id, Lang lang, String text) {
                    guard(() -> offlinePiece(id, lang, text));
                }
            }, forcedLang);
            vosk.setExpected(expected);
        }
        segmenter = new VoiceSegmenter(Math.min(prefs.silenceMs(), 650), prefs.turnPauseMs(), vosk,
                new VoiceSegmenter.Listener() {
                    @Override
                    public void onLevel(float lv) {
                        level.push(lv);
                        faceLevel.push(lv);
                    }

                    @Override
                    public void onSpeechStart() {
                        guard(() -> {
                            turnEndPending = false;
                            main.removeCallbacks(turnEndRun);
                            if (liveBubble.getVisibility() != View.VISIBLE) {
                                liveBubble.setBackground(round(0xFF0F1F17, 18, 0xFF1F5135));
                                liveOrig.setTextColor(GREEN);
                                liveOrig.setText("در حال شنیدن…");
                                liveTrans.setText("");
                                setEn(liveEn, "");
                                liveBubble.setVisibility(View.VISIBLE);
                            }
                        });
                    }

                    @Override
                    public void onChunk(int id, byte[] pcm) {
                        guard(() -> onlineChunk(id, pcm));
                    }

                    @Override
                    public void onDiscarded() {
                        guard(() -> {
                            if (pendingChunks == 0) liveBubble.setVisibility(View.GONE);
                        });
                    }

                    @Override
                    public void onLongSilence() {
                        guard(() -> {
                            turnEndPending = true;
                            turnEndAt = System.currentTimeMillis();
                            liveBubble.setVisibility(View.GONE);
                            maybeEndTurn();
                        });
                    }

                    @Override
                    public void onMicError(String message) {
                        guard(() -> {
                            stopAuto();
                            setStatus(message, false);
                            toast(message);
                        });
                    }
                });
        segmenter.start();
    }

    private Lang expectedLang() {
        if (forcedLang != null) return forcedLang;
        if (turn != null) return turn.lang;
        return lastTurnLang != null ? lastTurnLang.other() : Lang.FA;
    }

    /** Live words while someone is talking + instant offline translation of them. */
    private void livePartial(Lang lang, String text) {
        if (!autoMode) return;
        boolean ko = lang == Lang.KO;
        liveBubble.setBackground(round(ko ? 0xFF0B1A2B : 0xFF17130B, 18, ko ? 0xFF2F5A8A : 0xFF6B4A12));
        liveBubble.setVisibility(View.VISIBLE);
        liveOrig.setTextColor(ko ? BLUE_TXT : AMBER_TXT);
        liveOrig.setText(text);
        level.setColor(ko ? BLUE : AMBER);
        faceLevel.setColor(ko ? BLUE : AMBER);
        updateFace(lang, text, null);
        tr.translateOfflineLatest(text, lang, new TranslationEngine.Callback() {
            @Override
            public void onResult(String r, String en, boolean llm) {
                if (!autoMode || liveBubble.getVisibility() != View.VISIBLE) return;
                liveTrans.setText(r);
                setEn(liveEn, en);
                updateFace(lang, text, r, en);
            }

            @Override
            public void onError(String m) {
            }
        });
    }

    private Piece piece(int id) {
        Piece p = pieces.get(id);
        if (p == null) {
            p = new Piece();
            p.id = id;
            pieces.put(id, p);
        }
        return p;
    }

    /** The offline recognizer finished a piece and decided its language. */
    private void offlinePiece(int id, Lang lang, String text) {
        if (!autoMode) return;
        final Piece p = piece(id);
        if (vosk != null && forcedLang == null && p.turn == null) vosk.setExpected(lang);
        if (p.online) return;                         // the accurate online result is already in
        if (text == null || text.trim().isEmpty()) {
            if (!p.onlinePending) pieces.remove(id);
            maybeEndTurn();
            return;
        }
        p.lang = lang;
        p.text = text.trim();
        if (pendingChunks == 0) liveBubble.setVisibility(View.GONE);
        place(p);
        // Instant offline translation…
        tr.translateOffline(p.text, lang, new TranslationEngine.Callback() {
            @Override
            public void onResult(String r, String en, boolean llm) {
                if (p.online) return;
                p.tr = r;
                p.en = en;
                render(p.turn);
                maybeEndTurn();
            }

            @Override
            public void onError(String m) {
                maybeEndTurn();
            }
        });
        // …and, without Gemini, a text-AI upgrade (Claude/GLM) if a key is set.
        if (!liveOnline && prefs.hasLlm() && prefs.mode() != Prefs.MODE_FAST) {
            tr.translateFinal(p.text, lang, false, new TranslationEngine.Callback() {
                @Override
                public void onResult(String r, String en, boolean llm) {
                    if (!llm || p.online) return;
                    p.tr = r;
                    p.en = en;
                    p.online = true;
                    render(p.turn);
                }

                @Override
                public void onError(String m) {
                }
            });
        }
    }

    /** The same audio piece goes to Gemini for an accurate result (if the service is available). */
    private void onlineChunk(int id, byte[] pcm) {
        if (!autoMode || !liveOnline || !tr.onlineAvailable()) {
            if (!liveOffline && pendingChunks == 0) liveBubble.setVisibility(View.GONE);
            if (!liveOffline && !tr.onlineAvailable()) {
                setStatus("سرویس آنلاین موقتاً شلوغ است؛ کمی بعد دوباره امتحان می‌شود (مدل‌های آفلاین را دانلود کنید تا هیچ‌وقت متوقف نشود)", false);
            }
            return;
        }
        final Piece p = piece(id);
        p.onlinePending = true;
        pendingChunks++;
        if (!liveOffline) liveOrig.setText("در حال ترجمه…");
        tr.transcribeTranslate(pcm, expectedLang(), forcedLang != null, new TranslationEngine.AudioCallback() {
            @Override
            public void onResult(Lang l, String text, String translation, String english) {
                pendingChunks--;
                p.onlinePending = false;
                if (!autoMode && p.turn == null) return;
                guard(() -> {
                    p.online = true;
                    p.text = text;
                    p.tr = translation;
                    p.en = english;
                    if (p.turn == null) {
                        p.lang = l;
                        place(p);
                    } else if (l != p.lang && p.turn.pieces.size() == 1 && !p.turn.finished) {
                        p.lang = l;                      // Gemini corrects the language
                        p.turn.lang = l;
                        styleBubble(p.turn.views, l);
                    }
                    render(p.turn);
                    if (pendingChunks == 0 && !liveOffline) liveBubble.setVisibility(View.GONE);
                    maybeEndTurn();
                });
            }

            @Override
            public void onNothing() {
                pendingChunks--;
                p.onlinePending = false;
                if (!liveOffline && pendingChunks == 0) liveBubble.setVisibility(View.GONE);
                maybeEndTurn();
            }

            @Override
            public void onError(String m) {
                pendingChunks--;
                p.onlinePending = false;
                if (!liveOffline && pendingChunks == 0) liveBubble.setVisibility(View.GONE);
                if (!onlineNoteShown) {
                    onlineNoteShown = true;
                    setStatus((liveOffline ? "آنلاین در دسترس نیست؛ با ترجمهٔ آفلاین ادامه می‌دهیم — " : "خطای Gemini: ") + m, !liveOffline);
                }
                maybeEndTurn();
            }
        });
    }

    /** Put a piece into the current turn (same speaker) or start a new turn (other speaker). */
    private void place(Piece p) {
        if (turn != null && turn.lang != p.lang) finishLiveTurn(false);
        if (turn == null) {
            turn = new Turn();
            turn.lang = p.lang;
            turn.views = addBubble(p.lang, p.text);
        }
        p.turn = turn;
        turn.pieces.add(p);
        render(turn);
        setStatus("گوش می‌دهم… (" + p.lang.label + " ادامه دهد یا طرف مقابل جواب بدهد)", true);
    }

    /** Shows a turn's pieces: original, translation, English; marks how accurate it is. */
    private void render(Turn t) {
        if (t == null || t.views == null) return;
        StringBuilder o = new StringBuilder(), r = new StringBuilder(), e = new StringBuilder();
        int online = 0, n = 0;
        for (Piece p : t.pieces) {
            if (p.text.isEmpty()) continue;
            n++;
            if (p.online) online++;
            if (o.length() > 0) o.append(' ');
            o.append(p.text);
            if (!p.tr.isEmpty()) {
                if (r.length() > 0) r.append(' ');
                r.append(p.tr);
            }
            if (!p.en.isEmpty()) {
                if (e.length() > 0) e.append(' ');
                e.append(p.en);
            }
        }
        t.text.setLength(0);
        t.text.append(o);
        t.best = r.toString();
        t.bestEn = e.toString();
        t.bestFor = o.toString();
        t.views[2].setText(o.toString());
        t.views[0].setText(r.length() == 0 ? "…" : r.toString());
        setEn(t.views[3], e.toString());
        String acc = online == 0 ? "ترجمهٔ آفلاین" : (online == n ? "ترجمهٔ دقیق (آنلاین)" : "در حال دقیق‌تر شدن…");
        t.views[1].setText(t.lang.label + "  ·  " + acc);
        updateFace(t.lang, o.toString(), r.length() == 0 ? null : r.toString(), e.toString());
        scrollDown();
    }

    private void styleBubble(TextView[] v, Lang l) {
        boolean ko = l == Lang.KO;
        View b = (View) v[0].getParent();
        b.setBackground(round(ko ? BLUE_BG : AMBER_BG, 18, ko ? 0xFF1E3A5C : 0xFF4A3510));
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) b.getLayoutParams();
        lp.gravity = ko ? Gravity.LEFT : Gravity.RIGHT;
        b.setLayoutParams(lp);
        v[2].setTextColor(ko ? BLUE_TXT : AMBER_TXT);
    }

    /**
     * End of a turn (long silence or second tap): wait briefly (max 2.5 s) for accurate online
     * pieces still on their way, then deliver; never longer, so the conversation keeps its pace.
     */
    private void maybeEndTurn() {
        if (!autoMode || !turnEndPending) return;
        if (turn == null) {
            if (forcedLang != null && !ttsBusy && pendingChunks == 0) stopAuto();
            return;
        }
        boolean waitingOnline = false, waitingOffline = false;
        for (Piece p : turn.pieces) {
            if (p.onlinePending) waitingOnline = true;
            if (!p.online && p.tr.isEmpty() && !p.text.isEmpty()) waitingOffline = true;
        }
        long waited = System.currentTimeMillis() - turnEndAt;
        if ((waitingOnline && waited < 2500) || (waitingOffline && waited < 1500)) {
            main.removeCallbacks(maybeEndRun);
            main.postDelayed(maybeEndRun, 150);
            return;
        }
        turnEndPending = false;
        finishLiveTurn(true);
        if (forcedLang != null && !ttsBusy) stopAuto();
    }

    private final Runnable maybeEndRun = () -> guard(this::maybeEndTurn);

    private void finishLiveTurn(boolean speakIt) {
        final Turn t = turn;
        if (t == null) return;
        turn = null;
        t.finished = true;
        lastTurnLang = t.lang;
        if (vosk != null && forcedLang == null) vosk.setExpected(t.lang.other());
        render(t);
        String full = t.text.toString();
        if (!full.isEmpty()) tr.addHistory(t.lang, full);
        if (speakIt && autoMode && prefs.autoSpeak() && t.best != null && !t.best.isEmpty()) {
            ttsBusy = true;
            if (segmenter != null) segmenter.setPaused(true);    // don't hear our own voice
            liveBubble.setVisibility(View.GONE);
            setStatus("در حال خواندن ترجمه…", true);
            if (!speak(t.best, t.lang.other())) onTtsDone();
        }
    }

    private void stopAuto() {
        autoMode = false;
        main.removeCallbacks(turnEndRun);
        main.removeCallbacks(listenAutoRun);
        main.removeCallbacks(maybeEndRun);
        if (turn != null) {
            if (segmenter != null) finishLiveTurn(false);
            else finishTurn(false);
        }
        if (speech.isActive()) speech.cancel();
        if (segmenter != null) {
            segmenter.stop();
            segmenter = null;
        }
        if (vosk != null) {
            vosk.stop();
            vosk = null;
        }
        ttsBusy = false;
        forcedLang = null;
        pendingChunks = 0;
        turnEndPending = false;
        setMicUi(null);
        btnAuto.setText("خودکار");
        btnAuto.setBackground(ripple(round(0xFF13281F, 22, 0xFF1F5135)));
        btnAuto.setTextColor(GREEN);
        liveBubble.setVisibility(View.GONE);
        level.clear();
        faceLevel.clear();
        setStatus("آماده", true);
    }

    private void listenAuto() {
        if (!autoMode || ttsBusy || speech.isActive() || segmenter != null) return;
        // While someone's turn is open, expect them to continue; otherwise expect the other person.
        Lang primary = turn != null ? turn.lang : (lastTurnLang != null ? lastTurnLang.other() : Lang.FA);
        speech.start(primary, true);
    }

    /** Which language was spoken: the recognizer's own detection, else the script of the text. */
    private static Lang detect(String text, String detectedTag, Lang fallback) {
        if (detectedTag != null) {
            String d = detectedTag.toLowerCase();
            if (d.startsWith("ko")) return Lang.KO;
            if (d.startsWith("fa") || d.startsWith("pes")) return Lang.FA;
        }
        int ko = 0, fa = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if ((c >= 0xAC00 && c <= 0xD7A3) || (c >= 0x1100 && c <= 0x11FF) || (c >= 0x3130 && c <= 0x318F)) ko++;
            else if ((c >= 0x0600 && c <= 0x06FF) || (c >= 0xFB50 && c <= 0xFDFF) || (c >= 0xFE70 && c <= 0xFEFF)) fa++;
        }
        if (ko > fa) return Lang.KO;
        if (fa > ko) return Lang.FA;
        return fallback;
    }

    /** Live words while someone is talking. */
    private void autoPartial(String text) {
        main.removeCallbacks(turnEndRun);                // someone is talking: the turn is not over
        Lang l = detect(text, null, speech.lang());
        if (turn != null && l != turn.lang && text.length() >= 2) {
            finishTurn(false);                           // the other person started: close the previous turn now
        }
        boolean ko = l == Lang.KO;
        liveBubble.setBackground(round(ko ? 0xFF0B1A2B : 0xFF17130B, 18, ko ? 0xFF2F5A8A : 0xFF6B4A12));
        liveBubble.setVisibility(View.VISIBLE);
        liveOrig.setText(text);
        liveOrig.setTextColor(ko ? BLUE_TXT : AMBER_TXT);
        level.setColor(ko ? BLUE : AMBER);
        faceLevel.setColor(ko ? BLUE : AMBER);
        final int seq = ++partialSeq;
        tr.translateQuick(text, l, new TranslationEngine.Callback() {
            @Override
            public void onResult(String r, String en, boolean llm) {
                if (seq == partialSeq) {
                    liveTrans.setText(r);
                    setEn(liveEn, en);
                }
            }

            @Override
            public void onError(String m) {
            }
        });
    }

    /** A finished segment (the speaker paused briefly). Same speaker → extend the turn. */
    private void autoSegment(String text, String detectedTag, Lang primary) {
        partialSeq++;
        liveBubble.setVisibility(View.GONE);
        Lang l = detect(text, detectedTag, primary);
        if (turn != null && l != turn.lang) finishTurn(false);
        if (turn == null) {
            turn = new Turn();
            turn.lang = l;
            turn.text.append(text);
            turn.views = addBubble(l, text);
        } else {
            turn.text.append(' ').append(text);
            turn.views[2].setText(turn.text.toString());
            scrollDown();
        }
        final Turn t = turn;
        final String snapshot = t.text.toString();
        updateFace(t.lang, snapshot, null);

        // Quick on-device translation right away…
        tr.translateQuick(snapshot, t.lang, new TranslationEngine.Callback() {
            @Override
            public void onResult(String r, String en, boolean llm) {
                if (t.best == null || !t.bestIsLlm) {
                    if (snapshot.equals(t.text.toString()) || t.best == null) {
                        t.views[0].setText(r);
                        setEn(t.views[3], en);
                    }
                }
            }

            @Override
            public void onError(String m) {
            }
        });
        // …and the accurate translation in the background, so it is ready the moment the turn ends.
        tr.translateFinal(snapshot, t.lang, false, new TranslationEngine.Callback() {
            @Override
            public void onResult(String r, String en, boolean llm) {
                if (!snapshot.equals(t.text.toString())) return;   // the speaker said more meanwhile
                t.bestFor = snapshot;
                t.best = r;
                t.bestEn = en;
                t.bestIsLlm = llm;
                t.views[0].setText(r);
                setEn(t.views[3], en);
                t.views[1].setText(t.lang.label + (llm ? "  ·  ترجمهٔ دقیق" : "  ·  ترجمهٔ آفلاین"));
            }

            @Override
            public void onError(String m) {
            }
        });
        main.removeCallbacks(turnEndRun);
        main.postDelayed(turnEndRun, prefs.turnPauseMs());
    }

    private void endTurnByPause() {
        if (autoMode && turn != null) finishTurn(true);
    }

    /** Close the current turn and deliver its translation (spoken, if nobody else is talking). */
    private void finishTurn(final boolean speakIt) {
        final Turn t = turn;
        if (t == null) return;
        turn = null;
        main.removeCallbacks(turnEndRun);
        t.finished = true;
        lastTurnLang = t.lang;
        final String full = t.text.toString();
        tr.addHistory(t.lang, full);
        if (full.equals(t.bestFor) && t.best != null) {
            deliverTurn(t, t.best, t.bestEn, speakIt);
            return;
        }
        tr.translateFinal(full, t.lang, false, new TranslationEngine.Callback() {
            @Override
            public void onResult(String r, String en, boolean llm) {
                t.bestFor = full;
                t.best = r;
                t.bestEn = en;
                t.bestIsLlm = llm;
                t.views[1].setText(t.lang.label + (llm ? "  ·  ترجمهٔ دقیق" : "  ·  ترجمهٔ آفلاین"));
                deliverTurn(t, r, en, speakIt);
            }

            @Override
            public void onError(String m) {
                t.views[0].setText("(ترجمه انجام نشد)");
            }
        });
    }

    private void deliverTurn(Turn t, String translation, String en, boolean speakIt) {
        t.views[0].setText(translation);
        setEn(t.views[3], en);
        updateFace(t.lang, t.text.toString(), translation, en);
        scrollDown();
        if (speakIt && autoMode && prefs.autoSpeak()) {
            // Stop listening while the translation is read aloud, so the mic doesn't hear it.
            ttsBusy = true;
            main.removeCallbacks(listenAutoRun);
            if (speech.isActive()) speech.cancel();
            if (segmenter != null) segmenter.setPaused(true);
            liveBubble.setVisibility(View.GONE);
            setStatus("در حال خواندن ترجمه…", true);
            if (!speak(translation, t.lang.other())) onTtsDone();
        }
    }

    private void onTtsDone() {
        if (!ttsBusy) return;
        ttsBusy = false;
        if (forcedLang != null && autoMode) {
            stopAuto();
            return;
        }
        if (segmenter != null) {
            // A short delay so the end of the spoken translation isn't picked up.
            main.postDelayed(() -> {
                if (segmenter != null && !ttsBusy) segmenter.setPaused(false);
            }, 250);
            setStatus("گوش می‌دهم…", true);
            return;
        }
        if (autoMode) {
            main.removeCallbacks(listenAutoRun);
            main.postDelayed(listenAutoRun, 150);
        }
    }

    private void setMicUi(Lang active) {
        btnFa.setText(active == Lang.FA ? "توقف" : "فارسی");
        btnKo.setText(active == Lang.KO ? "توقف" : "한국어");
        faceBtnFa.setText(active == Lang.FA ? "توقف" : "به فارسی صحبت کنید");
        faceBtnKo.setText(active == Lang.KO ? "정지" : "한국어로 말하기");
        float faA = active == null || active == Lang.FA ? 1f : 0.45f;
        float koA = active == null || active == Lang.KO ? 1f : 0.45f;
        btnFa.setAlpha(faA);
        faceBtnFa.setAlpha(faA);
        btnKo.setAlpha(koA);
        faceBtnKo.setAlpha(koA);
    }

    private void updateFace(Lang from, String original, String translation, String en) {
        updateFace(from, original, translation);
        if (en != null && faceBottomEn != null) setEn(faceBottomEn, en);
    }

    /** English line for double-checking (hidden when empty or turned off). */
    private void setEn(TextView v, String en) {
        if (v == null) return;
        boolean show = en != null && !en.trim().isEmpty() && prefs.showEnglish();
        v.setText(show ? "EN: " + en.trim() : "");
        v.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    private TextView enView(float sp) {
        TextView e = text("", sp, 0xFFB8C4D0, false);
        e.setTypeface(Typeface.DEFAULT, Typeface.ITALIC);
        e.setTextDirection(View.TEXT_DIRECTION_LTR);
        e.setVisibility(View.GONE);
        return e;
    }

    private void updateFace(Lang from, String original, String translation) {
        String ko = from == Lang.KO ? original : translation;
        String fa = from == Lang.FA ? original : translation;
        if (ko != null) {
            faceTopMain.setText(ko);
            faceBottomSub.setText(ko);
        }
        if (fa != null) {
            faceBottomMain.setText(fa);
            faceTopSub.setText(fa);
        }
    }

    private final java.util.HashSet<Lang> ttsWarned = new java.util.HashSet<>();

    private boolean speak(String text, Lang lang) {
        if (tts == null || !ttsReady) {
            toast("موتور صدای گوشی آماده نیست");
            return false;
        }
        int r = tts.setLanguage(lang.locale);
        if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
            if (!ttsWarned.contains(lang)) {             // tell once, not on every sentence
                ttsWarned.add(lang);
                toast(lang == Lang.FA
                        ? "موتور صدای این گوشی فارسی ندارد؛ ترجمهٔ فارسی فقط نوشته می‌شود (ترجمهٔ کره‌ای خوانده می‌شود)"
                        : "صدای " + lang.label + " روی گوشی نصب نیست (تنظیمات › خروجی متن به گفتار)");
            }
            return false;
        }
        return tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "pol" + System.nanoTime()) == TextToSpeech.SUCCESS;
    }

    // ------------------------------------------------------------------ screens

    private View buildConversation() {
        LinearLayout s = vbox();
        s.setPadding(dp(16), dp(16), dp(16), 0);

        LinearLayout head = hbox();
        head.addView(text("پُل", 26, TEXT, true), new LinearLayout.LayoutParams(0, -2, 1f));
        chipMode = chip();
        chipNoise = chip();
        head.addView(chipMode);
        LinearLayout.LayoutParams cp = lp(-2, -2);
        cp.setMarginStart(dp(6));
        head.addView(chipNoise, cp);
        chipTone = chip();
        chipTone.setClickable(true);
        chipTone.setFocusable(true);
        chipTone.setOnClickListener(v -> toggleTone());
        LinearLayout.LayoutParams ct = lp(-2, -2);
        ct.setMarginStart(dp(6));
        head.addView(chipTone, ct);
        s.addView(head);

        statusText = text("آماده", 13, MUTED, false);
        s.addView(statusText, lpm(-1, -2, 4));

        msgScroll = new ScrollView(this);
        msgList = vbox();
        msgList.setPadding(0, dp(4), 0, dp(12));
        msgScroll.addView(msgList);
        emptyHint = text("«خودکار» را بزنید و راحت با هم صحبت کنید: اپ زبان هر نفر را خودش تشخیص می‌دهد، وسط حرف کسی را قطع نمی‌کند و وقتی حرفش تمام شد ترجمه را می‌خواند.\n\nیا با دکمه‌های «فارسی» و «한국어» دستی صحبت کنید.\nروی هر پیام بزنید تا دوباره خوانده شود؛ برای کپی، نگه دارید.", 15, MUTED, false);
        emptyHint.setGravity(Gravity.CENTER);
        msgList.addView(emptyHint, lpm(-1, -2, 60));
        s.addView(msgScroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        liveBubble = vbox();
        liveBubble.setPadding(dp(14), dp(10), dp(14), dp(12));
        liveBubble.addView(text("در حال شنیدن و ترجمهٔ همزمان…", 11, MUTED, false));
        liveOrig = text("", 14, BLUE_TXT, false);
        liveTrans = text("", 17, TEXT, false);
        liveBubble.addView(liveOrig, lpm(-1, -2, 4));
        liveBubble.addView(liveTrans, lpm(-1, -2, 4));
        liveEn = enView(13);
        liveBubble.addView(liveEn, lpm(-1, -2, 4));
        liveBubble.setVisibility(View.GONE);
        s.addView(liveBubble, lpm(-1, -2, 4));

        level = new LevelView(this, BLUE);
        s.addView(level, lpm(-1, dp(26), 8));

        LinearLayout row = hbox();
        btnFa = button("فارسی", AMBER, AMBER_DARK, 22);
        btnKo = button("한국어", BLUE, BLUE_DARK, 22);
        btnFa.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        btnKo.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        btnFa.setOnClickListener(v -> onMic(Lang.FA));
        btnKo.setOnClickListener(v -> onMic(Lang.KO));
        btnAuto = button("خودکار", 0xFF13281F, GREEN, 22);
        btnAuto.setBackground(ripple(round(0xFF13281F, 22, 0xFF1F5135)));
        btnAuto.setContentDescription("گفتگوی خودکار با تشخیص زبان");
        btnAuto.setOnClickListener(v -> toggleAuto());
        row.addView(btnFa, new LinearLayout.LayoutParams(0, dp(68), 1f));
        LinearLayout.LayoutParams ba = new LinearLayout.LayoutParams(0, dp(68), 0.85f);
        ba.setMarginStart(dp(10));
        row.addView(btnAuto, ba);
        LinearLayout.LayoutParams br = new LinearLayout.LayoutParams(0, dp(68), 1f);
        br.setMarginStart(dp(10));
        row.addView(btnKo, br);
        LinearLayout.LayoutParams rp = lpm(-1, -2, 8);
        rp.bottomMargin = dp(12);
        s.addView(row, rp);

        refreshChips();
        return s;
    }

    private TextView[] addBubble(final Lang from, String original) {
        if (emptyHint != null) {
            msgList.removeView(emptyHint);
            emptyHint = null;
        }
        boolean ko = from == Lang.KO;
        LinearLayout b = vbox();
        b.setBackground(round(ko ? BLUE_BG : AMBER_BG, 18, ko ? 0xFF1E3A5C : 0xFF4A3510));
        b.setPadding(dp(14), dp(10), dp(14), dp(12));
        final TextView o = text(original, 14, ko ? BLUE_TXT : AMBER_TXT, false);
        final TextView t = text("…", 17, TEXT, false);
        TextView meta = text(from.label, 11, MUTED, false);
        TextView en = enView(13);
        o.setMaxWidth(dp(290));
        t.setMaxWidth(dp(290));
        en.setMaxWidth(dp(290));
        b.addView(o);
        b.addView(t, lpm(-2, -2, 4));
        b.addView(en, lpm(-2, -2, 4));
        b.addView(meta, lpm(-2, -2, 6));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
        p.topMargin = dp(10);
        p.gravity = ko ? Gravity.LEFT : Gravity.RIGHT;
        msgList.addView(b, p);
        b.setOnClickListener(v -> speak(t.getText().toString(), from.other()));
        b.setOnLongClickListener(v -> {
            copy(o.getText() + "\n" + t.getText());
            return true;
        });
        scrollDown();
        return new TextView[]{t, meta, o, en};
    }

    private View buildFace() {
        LinearLayout s = vbox();

        // Top half: for the Korean speaker sitting across the table (rotated 180°).
        LinearLayout top = vbox();
        top.setBackgroundColor(0xFF0B1A2B);
        top.setPadding(dp(20), dp(16), dp(20), dp(16));
        top.setRotation(180f);
        top.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        top.addView(text("한국어", 13, BLUE, true));
        top.addView(new View(this), new LinearLayout.LayoutParams(-1, 0, 1f));
        faceTopSub = text("", 13, 0xFF7FA3C8, false);
        faceTopMain = text("상대방의 말이 여기에 번역됩니다", 24, TEXT, true);
        limit(faceTopSub, 2);
        limit(faceTopMain, 5);
        top.addView(faceTopSub);
        top.addView(faceTopMain, lpm(-1, -2, 6));
        top.addView(new View(this), new LinearLayout.LayoutParams(-1, 0, 1f));
        faceBtnKo = button("한국어로 말하기", BLUE, BLUE_DARK, 30);
        faceBtnKo.setOnClickListener(v -> onMic(Lang.KO));
        LinearLayout.LayoutParams fk = new LinearLayout.LayoutParams(dp(220), dp(60));
        fk.gravity = Gravity.CENTER_HORIZONTAL;
        top.addView(faceBtnKo, fk);
        s.addView(top, new LinearLayout.LayoutParams(-1, 0, 1f));

        LinearLayout mid = hbox();
        mid.setBackgroundColor(NAV);
        mid.setPadding(dp(24), 0, dp(24), 0);
        faceLevel = new LevelView(this, BLUE);
        mid.addView(faceLevel, new LinearLayout.LayoutParams(0, dp(24), 1f));
        s.addView(mid, lp(-1, dp(44)));

        // Bottom half: for the Persian speaker.
        LinearLayout bottom = vbox();
        bottom.setBackgroundColor(0xFF17130B);
        bottom.setPadding(dp(20), dp(16), dp(20), dp(16));
        bottom.addView(text("فارسی", 13, AMBER, true));
        bottom.addView(new View(this), new LinearLayout.LayoutParams(-1, 0, 1f));
        faceBottomSub = text("", 13, 0xFFB39056, false);
        faceBottomMain = text("ترجمهٔ صحبت طرف مقابل اینجا نمایش داده می‌شود", 24, TEXT, true);
        limit(faceBottomSub, 2);
        limit(faceBottomMain, 5);
        bottom.addView(faceBottomSub);
        bottom.addView(faceBottomMain, lpm(-1, -2, 6));
        faceBottomEn = enView(14);
        limit(faceBottomEn, 3);
        bottom.addView(faceBottomEn, lpm(-1, -2, 6));
        bottom.addView(new View(this), new LinearLayout.LayoutParams(-1, 0, 1f));
        faceBtnFa = button("به فارسی صحبت کنید", AMBER, AMBER_DARK, 30);
        faceBtnFa.setOnClickListener(v -> onMic(Lang.FA));
        LinearLayout.LayoutParams ff = new LinearLayout.LayoutParams(dp(220), dp(60));
        ff.gravity = Gravity.CENTER_HORIZONTAL;
        bottom.addView(faceBtnFa, ff);
        s.addView(bottom, new LinearLayout.LayoutParams(-1, 0, 1f));
        return s;
    }

    private View buildText() {
        ScrollView sv = new ScrollView(this);
        LinearLayout s = vbox();
        s.setPadding(dp(16), dp(16), dp(16), dp(24));
        sv.addView(s);

        s.addView(text("ترجمهٔ متن", 22, TEXT, true));

        textDir = button("", SURF, TEXT, 14);
        textDir.setOnClickListener(v -> {
            String out = textOutput.getText().toString();
            textFrom = textFrom.other();
            updateTextDir();
            if (!out.isEmpty() && !OUT_HINT.equals(out)) textInput.setText(out);
            else quickText();
        });
        LinearLayout dirRow = hbox();
        dirRow.addView(textDir, new LinearLayout.LayoutParams(0, dp(48), 1f));
        textTone = button("", SURF, TEXT, 14);
        textTone.setOnClickListener(v -> toggleTone());
        LinearLayout.LayoutParams tt = new LinearLayout.LayoutParams(dp(120), dp(48));
        tt.setMarginStart(dp(8));
        dirRow.addView(textTone, tt);
        s.addView(dirRow, lpm(-1, -2, 12));

        LinearLayout inCard = card();
        textInput = new EditText(this);
        textInput.setTextColor(TEXT);
        textInput.setHintTextColor(0xFF6B7C8D);
        textInput.setHint("متن را اینجا بنویسید… / 여기에 입력하세요…");
        textInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        textInput.setBackground(null);
        textInput.setMinLines(3);
        textInput.setGravity(Gravity.TOP | Gravity.START);
        textInput.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
        textInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        textInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable e) {
                main.removeCallbacks(textRun);
                main.postDelayed(textRun, tr.modelsReady() ? 350 : 1000);
            }
        });
        inCard.addView(textInput, lp(-1, -2));
        s.addView(inCard, lpm(-1, -2, 12));

        LinearLayout outCard = vbox();
        outCard.setBackground(round(BLUE_BG, 20, 0xFF1E3A5C));
        outCard.setPadding(dp(14), dp(12), dp(14), dp(14));
        textOutLabel = text("", 12, BLUE_TXT, false);
        textOutput = text(OUT_HINT, 20, TEXT, true);
        textOutput.setTextIsSelectable(true);
        textOutput.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
        outCard.addView(textOutLabel);
        outCard.addView(textOutput, lpm(-1, -2, 6));
        textOutEn = enView(14);
        textOutEn.setTextIsSelectable(true);
        outCard.addView(textOutEn, lpm(-1, -2, 8));
        s.addView(outCard, lpm(-1, -2, 12));

        LinearLayout row = hbox();
        TextView accurate = button("ترجمهٔ دقیق", AMBER, AMBER_DARK, 12);
        TextView play = button("پخش", SURF, TEXT, 12);
        TextView cpy = button("کپی", SURF, TEXT, 12);
        TextView clear = button("پاک کردن", SURF, TEXT, 12);
        accurate.setOnClickListener(v -> accurateText());
        play.setOnClickListener(v -> {
            String o = textOutput.getText().toString();
            if (!o.isEmpty() && !OUT_HINT.equals(o)) speak(o, textFrom.other());
        });
        cpy.setOnClickListener(v -> copy(textOutput.getText().toString()));
        clear.setOnClickListener(v -> {
            textInput.setText("");
            textOutput.setText(OUT_HINT);
            setEn(textOutEn, "");
        });
        TextView[] bs = {accurate, play, cpy, clear};
        for (int i = 0; i < bs.length; i++) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, dp(46), i == 0 ? 1.4f : 1f);
            if (i > 0) p.setMarginStart(dp(8));
            row.addView(bs[i], p);
        }
        s.addView(row, lpm(-1, -2, 12));

        s.addView(text("«ترجمهٔ دقیق» با Claude انجام می‌شود و به کلید API در تنظیمات نیاز دارد. ترجمهٔ خودکار هنگام تایپ، آفلاین و روی خود گوشی است.", 12, MUTED, false), lpm(-1, -2, 14));

        updateTextDir();
        return sv;
    }

    private void updateTextDir() {
        textDir.setText(textFrom == Lang.FA ? "فارسی   ←   한국어" : "한국어   ←   فارسی");
        textOutLabel.setText(textFrom.other().label);
    }

    private void quickText() {
        final String t = textInput.getText().toString().trim();
        if (t.isEmpty()) {
            textOutput.setText(OUT_HINT);
            return;
        }
        textOutLabel.setText("در حال ترجمه…");
        tr.translateLatest(t, textFrom, new TranslationEngine.Callback() {
            @Override
            public void onResult(String r, String en, boolean llm) {
                if (t.equals(textInput.getText().toString().trim())) {
                    textOutput.setText(r);
                    setEn(textOutEn, en);
                    textOutLabel.setText(textFrom.other().label + (llm ? "  ·  " + (prefs.useGemini() ? "Gemini" : "AI") : "  ·  آفلاین"));
                }
            }

            @Override
            public void onError(String m) {
                textOutLabel.setText(m);
            }
        });
    }

    private void accurateText() {
        final String t = textInput.getText().toString().trim();
        if (t.isEmpty()) return;
        if (!prefs.hasLlm()) {
            toast("برای ترجمهٔ دقیق، کلید API (Gemini یا Claude) را در تنظیمات وارد کنید");
            return;
        }
        textOutLabel.setText("در حال ترجمهٔ دقیق…");
        tr.translateFinal(t, textFrom, true, new TranslationEngine.Callback() {
            @Override
            public void onResult(String r, String en, boolean llm) {
                textOutput.setText(r);
                setEn(textOutEn, en);
                textOutLabel.setText(textFrom.other().label + (llm ? "  ·  ترجمهٔ دقیق" : "  ·  آفلاین (اتصال برقرار نشد)"));
            }

            @Override
            public void onError(String m) {
                textOutLabel.setText(m);
            }
        });
    }

    private View buildSettings() {
        ScrollView sv = new ScrollView(this);
        LinearLayout s = vbox();
        s.setPadding(dp(16), dp(16), dp(16), dp(24));
        sv.addView(s);
        s.addView(text("تنظیمات", 22, TEXT, true));

        // Speed vs accuracy
        LinearLayout c1 = card();
        c1.addView(text("سرعت یا دقت", 16, TEXT, true));
        LinearLayout seg = hbox();
        seg.setBackground(round(BG, 14));
        seg.setPadding(dp(4), dp(4), dp(4), dp(4));
        String[] names = {"سریع", "متعادل", "دقیق"};
        for (int i = 0; i < 3; i++) {
            final int m = i;
            TextView b = button(names[i], BG, SOFT, 11);
            b.setOnClickListener(v -> {
                prefs.setMode(m);
                refreshSettings();
            });
            modeBtns[i] = b;
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, dp(44), 1f);
            if (i > 0) p.setMarginStart(dp(4));
            seg.addView(b, p);
        }
        c1.addView(seg, lpm(-1, -2, 10));
        modeDesc = text("", 13, MUTED, false);
        c1.addView(modeDesc, lpm(-1, -2, 8));
        s.addView(c1, lpm(-1, -2, 14));

        // Noise and voice
        LinearLayout c2 = card();
        c2.addView(text("کاهش نویز و صدا", 16, TEXT, true));
        compatSwitch = addSwitch(c2, "حالت سازگار تشخیص گفتار",
                "اگر صدا گرفته نمی‌شود روشن کنید: پنجرهٔ صوتی گوگل باز می‌شود. روی همهٔ گوشی‌ها کار می‌کند، ولی متن زنده هنگام صحبت ندارد.",
                prefs.compatVoice(), prefs::setCompatVoice);
        addSwitch(c2, "حذف نویز پیشرفته (آزمایشی)",
                "فیلتر نویز محیط، حذف پژواک و تشخیص سریع پایان جمله (اندروید ۱۳ به بالا). اگر بعد از روشن کردن صدا گرفته نشد، خاموشش کنید.",
                prefs.advancedNoise(), v -> {
                    prefs.setAdvancedNoise(v);
                    refreshChips();
                });
        addSwitch(c2, "پخش خودکار ترجمه", "ترجمه با صدای بلند برای طرف مقابل خوانده شود", prefs.autoSpeak(), prefs::setAutoSpeak);
        toneSwitch = addSwitch(c2, "لحن رسمی",
                "روشن: رسمی و مؤدبانه (شما · 존댓말) برای اداره، پزشک و غریبه‌ها\nخاموش: دوستانه و خودمانی (تو · 반말) برای دوستان\nاز بالای صفحهٔ گفتگو و متن هم با یک ضربه عوض می‌شود.",
                prefs.formal(), v -> {
                    prefs.setFormal(v);
                    refreshTone();
                });
        addSwitch(c2, "نمایش ترجمهٔ انگلیسی (EN)", "کنار همهٔ ترجمه‌ها یک ترجمهٔ انگلیسی هم نشان داده می‌شود تا درستی ترجمه را بررسی کنید",
                prefs.showEnglish(), prefs::setShowEnglish);
        s.addView(c2, lpm(-1, -2, 14));

        // Speech test / diagnostics
        LinearLayout cd = card();
        cd.addView(text("آزمایش تشخیص گفتار", 16, TEXT, true));
        cd.addView(text("اگر صدا گرفته نمی‌شود، یکی از دکمه‌ها را بزنید و یک جمله بگویید. مراحل اینجا نوشته می‌شود؛ اگر مشکل ماند، از همین بخش عکس بفرستید.\nسرویس‌های گفتار روی گوشی: " + speech.allServices(), 12, MUTED, false), lpm(-1, -2, 6));
        LinearLayout trow = hbox();
        TextView tFa = button("آزمایش فارسی", BG, SOFT, 11);
        TextView tKo = button("한국어 테스트", BG, SOFT, 11);
        tFa.setBackground(ripple(round(BG, 11, BORDER)));
        tKo.setBackground(ripple(round(BG, 11, BORDER)));
        tFa.setOnClickListener(v -> runSpeechTest(Lang.FA));
        tKo.setOnClickListener(v -> runSpeechTest(Lang.KO));
        trow.addView(tFa, new LinearLayout.LayoutParams(0, dp(44), 1f));
        LinearLayout.LayoutParams tk = new LinearLayout.LayoutParams(0, dp(44), 1f);
        tk.setMarginStart(dp(8));
        trow.addView(tKo, tk);
        cd.addView(trow, lpm(-1, -2, 10));
        TextView full = button("عیب‌یابی کامل (همهٔ بخش‌ها)", AMBER, AMBER_DARK, 12);
        full.setOnClickListener(v -> runFullDiagnostics());
        cd.addView(full, lpm(-1, dp(46), 10));
        TextView copyDiag = button("کپی گزارش", BG, SOFT, 11);
        copyDiag.setBackground(ripple(round(BG, 11, BORDER)));
        copyDiag.setOnClickListener(v -> copy(diagLog.getText().toString()));
        cd.addView(copyDiag, lpm(-1, dp(40), 8));
        diagLog = text("", 12, SOFT, false);
        diagLog.setTextIsSelectable(true);
        cd.addView(diagLog, lpm(-1, -2, 10));
        s.addView(cd, lpm(-1, -2, 14));

        // AI service: Google Gemini (recommended) or Claude / GLM (Anthropic-compatible)
        LinearLayout c3 = card();
        c3.addView(text("ترجمهٔ دقیق و گفتگوی خودکار با هوش مصنوعی", 16, TEXT, true));
        c3.addView(text("بدون کلید، ترجمه با مدل آفلاین گوشی انجام می‌شود (سریع ولی ساده‌تر). با کلید، ترجمه دقیق و با لحن انتخابی است.\n«Google Gemini» پیشنهاد می‌شود: کلید رایگان دارد و گفتگوی خودکار پیوسته (تشخیص زبان از روی صدا، بدون قطعی) فقط با آن کار می‌کند.", 13, MUTED, false), lpm(-1, -2, 6));

        LinearLayout prov = hbox();
        prov.setBackground(round(BG, 14));
        prov.setPadding(dp(4), dp(4), dp(4), dp(4));
        final TextView pGem = button("Google Gemini", BG, SOFT, 11);
        final TextView pAnt = button("Claude / GLM", BG, SOFT, 11);
        prov.addView(pGem, new LinearLayout.LayoutParams(0, dp(44), 1f));
        LinearLayout.LayoutParams pa = new LinearLayout.LayoutParams(0, dp(44), 1f);
        pa.setMarginStart(dp(4));
        prov.addView(pAnt, pa);
        c3.addView(prov, lpm(-1, -2, 10));

        // Gemini fields
        final LinearLayout gemBox = vbox();
        gemBox.addView(text("کلید رایگان را از aistudio.google.com/apikey بگیرید (با حساب گوگل، «Create API key»).", 12, MUTED, false), lpm(-1, -2, 8));
        gemBox.addView(text("کلید Gemini", 12, MUTED, false), lpm(-1, -2, 8));
        gemKeyInput = input("AIza…", prefs.geminiKey());
        gemKeyInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        gemBox.addView(gemKeyInput, lpm(-1, dp(48), 4));
        gemBox.addView(text("مدل", 12, MUTED, false), lpm(-1, -2, 8));
        gemModelInput = input("gemini-3.5-flash", prefs.geminiModel());
        gemBox.addView(gemModelInput, lpm(-1, dp(48), 4));
        c3.addView(gemBox);

        // Claude / GLM fields
        final LinearLayout antBox = vbox();
        LinearLayout presets = hbox();
        TextView pClaude = button("Claude (Anthropic)", BG, SOFT, 11);
        TextView pGlm = button("GLM (z.ai)", BG, SOFT, 11);
        pClaude.setBackground(ripple(round(BG, 11, BORDER)));
        pGlm.setBackground(ripple(round(BG, 11, BORDER)));
        pClaude.setOnClickListener(v -> {
            baseInput.setText("https://api.anthropic.com");
            modelInput.setText("claude-haiku-5-5");
        });
        pGlm.setOnClickListener(v -> {
            baseInput.setText("https://api.z.ai/api/anthropic");
            modelInput.setText("glm-4.5-air");
        });
        presets.addView(pClaude, new LinearLayout.LayoutParams(0, dp(44), 1f));
        LinearLayout.LayoutParams pg = new LinearLayout.LayoutParams(0, dp(44), 1f);
        pg.setMarginStart(dp(8));
        presets.addView(pGlm, pg);
        antBox.addView(presets, lpm(-1, -2, 10));
        antBox.addView(text("توجه: اشتراک Claude Pro شامل API نیست؛ کلید API باید در console.anthropic.com اعتبار (Billing) داشته باشد.", 12, MUTED, false), lpm(-1, -2, 8));
        antBox.addView(text("آدرس سرویس", 12, MUTED, false), lpm(-1, -2, 10));
        baseInput = input("https://api.anthropic.com", prefs.baseUrl());
        antBox.addView(baseInput, lpm(-1, dp(48), 4));
        antBox.addView(text("نام مدل", 12, MUTED, false), lpm(-1, -2, 8));
        modelInput = input("claude-haiku-5-5", prefs.model());
        antBox.addView(modelInput, lpm(-1, dp(48), 4));
        antBox.addView(text("کلید API", 12, MUTED, false), lpm(-1, -2, 8));
        keyInput = input("کلید را اینجا بچسبانید", prefs.apiKey());
        keyInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        antBox.addView(keyInput, lpm(-1, dp(48), 4));
        c3.addView(antBox);

        final Runnable showProv = () -> {
            boolean g = prefs.useGemini();
            pGem.setBackground(ripple(round(g ? AMBER : BG, 11)));
            pGem.setTextColor(g ? AMBER_DARK : SOFT);
            pAnt.setBackground(ripple(round(!g ? AMBER : BG, 11)));
            pAnt.setTextColor(!g ? AMBER_DARK : SOFT);
            gemBox.setVisibility(g ? View.VISIBLE : View.GONE);
            antBox.setVisibility(g ? View.GONE : View.VISIBLE);
        };
        pGem.setOnClickListener(v -> {
            prefs.setProvider("gemini");
            showProv.run();
            refreshSettings();
        });
        pAnt.setOnClickListener(v -> {
            prefs.setProvider("anthropic");
            showProv.run();
            refreshSettings();
        });
        showProv.run();

        TextView save = button("ذخیره و آزمایش", AMBER, AMBER_DARK, 12);
        apiResult = text("", 13, MUTED, false);
        apiResult.setTextIsSelectable(true);
        save.setOnClickListener(v -> {
            prefs.setGeminiKey(gemKeyInput.getText().toString());
            if (!gemModelInput.getText().toString().trim().equals(prefs.geminiModel())) prefs.setGeminiWorkingModel("");
            prefs.setGeminiModel(gemModelInput.getText().toString());
            prefs.setBaseUrl(baseInput.getText().toString());
            prefs.setModel(modelInput.getText().toString());
            prefs.setApiKey(keyInput.getText().toString());
            refreshSettings();
            hideKeyboard();
            if (!prefs.hasLlm()) {
                apiResult.setTextColor(MUTED);
                apiResult.setText("کلیدی وارد نشده؛ ترجمه فقط آفلاین انجام می‌شود.");
                return;
            }
            apiResult.setTextColor(MUTED);
            apiResult.setText("در حال آزمایش…");
            tr.testKey(new TranslationEngine.Callback() {
                @Override
                public void onResult(String r, String en, boolean llm) {
                    apiResult.setTextColor(GREEN);
                    apiResult.setText("کلید کار می‌کند ✓ (" + (prefs.useGemini() ? "Gemini" : "Claude/GLM") + ")\nنمونه: «안녕하세요, 만나서 반갑습니다.» ← " + r
                            + (en == null || en.isEmpty() ? "" : "\nEN: " + en));
                }

                @Override
                public void onError(String m) {
                    apiResult.setTextColor(0xFFFCA5A5);
                    apiResult.setText("کار نکرد:\n" + m);
                }
            });
        });
        c3.addView(save, lpm(-1, dp(46), 12));
        c3.addView(apiResult, lpm(-1, -2, 8));
        s.addView(c3, lpm(-1, -2, 14));

        // Offline speech recognition (Vosk)
        LinearLayout cv = card();
        cv.addView(text("تشخیص گفتار آفلاین (فارسی و کره‌ای)", 16, TEXT, true));
        cv.addView(text("گوش دادن و نوشتن کلمه‌به‌کلمهٔ صحبت روی خود گوشی؛ بدون اینترنت، بدون برنامهٔ Google و بدون تأخیر. یک بار دانلود (حدود ۱۳۵ مگابایت، بهتر است با Wi-Fi).", 13, MUTED, false), lpm(-1, -2, 6));
        voskStatus = text(VoskModels.status(this), 13, VoskModels.ready() ? GREEN : MUTED, false);
        cv.addView(voskStatus, lpm(-1, -2, 8));
        TextView vdl = button("دانلود / بارگذاری مدل‌های گفتار", AMBER, AMBER_DARK, 12);
        vdl.setOnClickListener(v -> prepareVosk(true));
        cv.addView(vdl, lpm(-1, dp(46), 10));
        s.addView(cv, lpm(-1, -2, 14));

        // Offline translation models
        LinearLayout c4 = card();
        c4.addView(text("مدل‌های ترجمهٔ آفلاین", 16, TEXT, true));
        modelStatus = text("…", 13, MUTED, false);
        c4.addView(modelStatus, lpm(-1, -2, 6));
        TextView dl = button("دانلود یا بررسی دوباره", SURF, TEXT, 12);
        dl.setBackground(ripple(round(BG, 12, BORDER)));
        dl.setOnClickListener(v -> downloadModels());
        c4.addView(dl, lpm(-1, dp(46), 10));
        s.addView(c4, lpm(-1, -2, 14));

        // Help
        LinearLayout c5 = card();
        c5.addView(text("راهنما", 16, TEXT, true));
        c5.addView(text("• بهترین حالت: مدل‌های گفتار و ترجمهٔ آفلاین دانلود شده باشند (همیشه کار می‌کند و بدون تأخیر است) و کلید Gemini هم وارد شده باشد (هر جا اینترنت باشد، متن و ترجمه دقیق‌تر می‌شود).\n"
                + "• اگر سرویس آنلاین شلوغ باشد، اپ خودکار با ترجمهٔ آفلاین ادامه می‌دهد و گفتگو متوقف نمی‌شود.\n"
                + "• موتور صدای بسیاری از گوشی‌ها فارسی ندارد؛ در این حالت ترجمهٔ فارسی فقط نوشته می‌شود و ترجمهٔ کره‌ای با صدا خوانده می‌شود.\n"
                + "• حالت «رو در رو»: گوشی را بین خود و طرف مقابل روی میز بگذارید؛ نیمهٔ بالا برای فرد کره‌ای برعکس نمایش داده می‌شود.\n"
                + "• در محیط شلوغ، گوشی را نزدیک دهان گوینده (حدود ۲۰ سانتی‌متر) بگیرید.", 13, MUTED, false), lpm(-1, -2, 6));
        s.addView(c5, lpm(-1, -2, 14));

        refreshSettings();
        return sv;
    }

    private void refreshSettings() {
        int mode = prefs.mode();
        for (int i = 0; i < 3; i++) {
            modeBtns[i].setBackground(ripple(round(i == mode ? AMBER : BG, 11)));
            modeBtns[i].setTextColor(i == mode ? AMBER_DARK : SOFT);
        }
        String[] desc = {
                "همه‌چیز با مدل آفلاین گوشی؛ کمترین تأخیر، حتی بدون اینترنت. پایان جمله زودتر تشخیص داده می‌شود.",
                "ترجمهٔ زنده با مدل آفلاین هنگام صحبت، و اصلاح نهایی هر جمله با Claude بلافاصله بعد از مکث (اگر کلید وارد شده باشد). پیشنهاد برای بیشتر موقعیت‌ها.",
                "مثل «متعادل»، ولی Claude جمله‌های قبلی گفتگو را هم می‌بیند و برای پایان جمله کمی بیشتر صبر می‌شود؛ مناسب پزشک، اداره و قرارداد."
        };
        String d = desc[mode];
        if (mode != Prefs.MODE_FAST && !prefs.hasLlm()) d += "\n(کلید API وارد نشده؛ فعلاً ترجمه آفلاین است.)";
        modeDesc.setText(d);
        refreshChips();
    }

    private void refreshChips() {
        if (chipMode == null) return;
        String[] names = {"سریع", "متعادل", "دقیق"};
        chipMode.setText("حالت: " + names[prefs.mode()]);
        chipNoise.setText(prefs.advancedNoise() ? "ضدنویز: قوی" : "ضدنویز: عادی");
        refreshTone();
    }

    private void toggleTone() {
        prefs.setFormal(!prefs.formal());
        refreshTone();
        toast((prefs.formal() ? "لحن رسمی" : "لحن دوستانه")
                + (!prefs.hasLlm() ? " — لحن فقط در ترجمهٔ دقیق (با کلید API) اعمال می‌شود؛ ترجمهٔ آفلاین لحن را تغییر نمی‌دهد" : ""));
        // Re-translate the text screen with the new tone.
        if (textInput != null && !textInput.getText().toString().trim().isEmpty() && prefs.hasLlm()) {
            accurateText();
        }
    }

    private void refreshTone() {
        boolean f = prefs.formal();
        String label = f ? "لحن: رسمی" : "لحن: دوستانه";
        int bg = f ? 0xFF1E293B : 0xFF2A1F0B;
        int fg = f ? 0xFFCBD5E1 : AMBER_TXT;
        if (chipTone != null) {
            chipTone.setText(label);
            chipTone.setBackground(ripple(round(bg, 14)));
            chipTone.setTextColor(fg);
        }
        if (textTone != null) {
            textTone.setText(label);
            textTone.setBackground(ripple(round(bg, 14)));
            textTone.setTextColor(fg);
        }
        if (toneSwitch != null && toneSwitch.isChecked() != f) toneSwitch.setChecked(f);
    }

    private TextView voskStatus;

    /** Offline speech models: load if downloaded; download when asked or on Wi-Fi. */
    private void prepareVosk(boolean userAsked) {
        if (VoskModels.ready() || VoskModels.busy()) {
            if (userAsked && VoskModels.ready()) toast("مدل‌های گفتار آفلاین آماده‌اند ✓");
            return;
        }
        if (!VoskModels.bothDownloaded(this) && !userAsked) {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null || cm.isActiveNetworkMetered()) {
                setStatus("برای گفتگوی بدون تأخیر و بدون اینترنت: تنظیمات › «تشخیص گفتار آفلاین» › دانلود", false);
                return;
            }
        }
        VoskModels.prepare(this, (msg, done, ok) -> {
            if (voskStatus != null) {
                voskStatus.setText(msg);
                voskStatus.setTextColor(done && ok ? GREEN : (done ? 0xFFFCA5A5 : MUTED));
            }
            if (!autoMode) setStatus(msg, !done || ok);
        });
    }

    private void downloadModels() {
        tr.prepareModels((msg, ready) -> {
            if (modelStatus != null) {
                modelStatus.setText(msg);
                modelStatus.setTextColor(ready ? GREEN : MUTED);
            }
            setStatus(msg, ready);
        });
    }

    private View buildNav() {
        LinearLayout n = hbox();
        n.setBackgroundColor(NAV);
        String[] labels = {"گفتگو", "رو در رو", "متن", "تنظیمات"};
        for (int i = 0; i < 4; i++) {
            final int k = i;
            TextView t = text(labels[i], 13, MUTED, true);
            t.setGravity(Gravity.CENTER);
            t.setClickable(true);
            t.setFocusable(true);
            t.setOnClickListener(v -> show(k));
            navItems[i] = t;
            n.addView(t, new LinearLayout.LayoutParams(0, -1, 1f));
        }
        return n;
    }

    private void show(int k) {
        for (int i = 0; i < 4; i++) {
            screens[i].setVisibility(i == k ? View.VISIBLE : View.GONE);
            navItems[i].setTextColor(i == k ? AMBER : MUTED);
            navItems[i].setBackground(i == k
                    ? new InsetDrawable(round(AMBER_BG, 18), dp(8), dp(12), dp(8), dp(12))
                    : null);
        }
        if (k != 2) hideKeyboard();
    }

    // ------------------------------------------------------------------ helpers

    private void setStatus(String s, boolean ok) {
        if (statusText == null) return;
        statusText.setText(s);
        statusText.setTextColor(ok ? GREEN : MUTED);
    }

    private void scrollDown() {
        msgScroll.post(() -> msgScroll.fullScroll(View.FOCUS_DOWN));
    }

    private void copy(String s) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("pol", s));
            toast("کپی شد");
        }
    }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        View f = getCurrentFocus();
        if (imm != null && f != null) imm.hideSoftInputFromWindow(f.getWindowToken(), 0);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    private GradientDrawable round(int color, float r) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(r));
        return g;
    }

    private GradientDrawable round(int color, float r, int stroke) {
        GradientDrawable g = round(color, r);
        g.setStroke(dp(1), stroke);
        return g;
    }

    private Drawable ripple(Drawable bg) {
        return new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), bg, null);
    }

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setLineSpacing(0f, 1.2f);
        t.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
        return t;
    }

    private TextView button(String s, int bg, int fg, float r) {
        TextView t = text(s, 15, fg, true);
        t.setGravity(Gravity.CENTER);
        t.setBackground(ripple(round(bg, r)));
        t.setClickable(true);
        t.setFocusable(true);
        t.setMinHeight(dp(44));
        t.setPadding(dp(10), 0, dp(10), 0);
        return t;
    }

    private TextView chip() {
        TextView t = text("", 12, SOFT, false);
        t.setBackground(round(SURF, 14));
        t.setPadding(dp(10), dp(5), dp(10), dp(5));
        return t;
    }

    private EditText input(String hint, String value) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setText(value);
        e.setSingleLine(true);
        e.setTextColor(TEXT);
        e.setHintTextColor(0xFF6B7C8D);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        e.setTextDirection(View.TEXT_DIRECTION_LTR);
        e.setBackground(round(BG, 12, BORDER));
        e.setPadding(dp(12), 0, dp(12), 0);
        return e;
    }

    private Switch addSwitch(LinearLayout parent, String title, String desc, boolean checked, final BoolSetter setter) {
        LinearLayout row = hbox();
        LinearLayout texts = vbox();
        texts.addView(text(title, 14, TEXT, false));
        texts.addView(text(desc, 12, MUTED, false), lpm(-1, -2, 2));
        row.addView(texts, new LinearLayout.LayoutParams(0, -2, 1f));
        Switch sw = new Switch(this);
        sw.setChecked(checked);
        sw.setContentDescription(title);
        sw.setOnCheckedChangeListener((b, on) -> setter.set(on));
        LinearLayout.LayoutParams sp = lp(-2, -2);
        sp.setMarginStart(dp(10));
        row.addView(sw, sp);
        parent.addView(row, lpm(-1, -2, 12));
        return sw;
    }

    private void limit(TextView t, int lines) {
        t.setMaxLines(lines);
        t.setEllipsize(TextUtils.TruncateAt.END);
    }

    private LinearLayout vbox() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private LinearLayout hbox() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    private LinearLayout card() {
        LinearLayout c = vbox();
        c.setBackground(round(SURF, 20));
        c.setPadding(dp(14), dp(14), dp(14), dp(14));
        return c;
    }

    private LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    private LinearLayout.LayoutParams lpm(int w, int h, int topDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.topMargin = dp(topDp);
        return p;
    }
}
