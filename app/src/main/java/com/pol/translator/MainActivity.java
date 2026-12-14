package com.pol.translator;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

public class MainActivity extends Activity implements Engine.Listener {

    private static final int BG = 0xFF0B1020, CARD = 0xFF151C30, LINE = 0xFF27314D,
            TEXT = 0xFFF4F6FB, MUTED = 0xFF98A2BF,
            FA1 = 0xFFF59E0B, FA2 = 0xFFEF6C3B, FA_BG = 0xFF2A1D12,
            KO1 = 0xFF4F8CFF, KO2 = 0xFF7C5CFF, KO_BG = 0xFF131F40,
            GO1 = 0xFF22C55E, GO2 = 0xFF0EA5A4;
    private static final int REQ_MIC = 7;

    private Prefs prefs;
    private Engine engine;
    private TextAi ai;

    private final View[] pages = new View[3];
    private final TextView[] tabs = new TextView[3];
    private LinearLayout list, live, face;
    private ScrollView scroll;
    private TextView status, hint, liveSrc, liveDst, btnAuto, btnFa, btnKo, faceTop, faceBottom;
    private LevelView level;
    private int pendingMode = -1;
    private final TextView[] scenarioChips = new TextView[Scenarios.ALL.length];
    private android.speech.tts.TextToSpeech phoneVoice;
    private boolean phoneVoiceReady;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        prefs = new Prefs(this);
        ai = new TextAi();
        engine = new Engine(prefs, ai, this);
        ai.prepare(prefs.geminiKey());
        phoneVoice = new android.speech.tts.TextToSpeech(this,
                st -> phoneVoiceReady = st == android.speech.tts.TextToSpeech.SUCCESS);

        FrameLayout root = new FrameLayout(this);
        root.setBackground(gradient(0xFF0B1020, 0xFF111A33, 0));
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);

        LinearLayout app = column();
        TextView title = text("پُل  ·  다리", 22, TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(dp(18), dp(12), dp(18), dp(8));
        app.addView(title);

        FrameLayout content = new FrameLayout(this);
        pages[0] = buildTalk();
        pages[1] = buildType();
        pages[2] = buildSettings();
        for (View p : pages) content.addView(p);
        app.addView(content, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout nav = row();
        String[] names = {"گفتگو", "نوشتاری", "تنظیمات"};
        for (int i = 0; i < 3; i++) {
            final int page = i;
            tabs[i] = text(names[i], 15, MUTED);
            tabs[i].setGravity(Gravity.CENTER);
            tabs[i].setOnClickListener(v -> show(page));
            nav.addView(tabs[i], new LinearLayout.LayoutParams(0, dp(56), 1));
        }
        app.addView(nav);
        root.addView(app);
        root.addView(buildFace());
        setContentView(root);
        show(prefs.geminiKey().isEmpty() ? 2 : 0);
    }

    // ---------------------------------------------------------------- pages

    private View buildTalk() {
        LinearLayout page = column();
        page.setPadding(dp(14), 0, dp(14), 0);

        LinearLayout top = row();
        status = text("", 13, MUTED);
        top.addView(status, new LinearLayout.LayoutParams(0, -2, 1));
        TextView faceBtn = chip("حالت رو‌در‌رو");
        faceBtn.setOnClickListener(v -> face.setVisibility(View.VISIBLE));
        top.addView(faceBtn);
        TextView phrasesBtn = chip("💬 جمله‌های آماده");
        phrasesBtn.setOnClickListener(v -> showPhrases());
        top.addView(phrasesBtn);
        page.addView(top);

        android.widget.HorizontalScrollView hs = new android.widget.HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout sc = row();
        for (int i = 0; i < Scenarios.ALL.length; i++) {
            final int k = i;
            TextView c = chip(Scenarios.ALL[i].name);
            scenarioChips[i] = c;
            c.setOnClickListener(v -> {
                prefs.setScenario(k);
                markScenario();
                engine.stop();
                engine.disconnect();      // the live sessions take the situation at connection time
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.setMargins(dp(3), dp(6), dp(3), dp(4));
            sc.addView(c, lp);
        }
        hs.addView(sc);
        page.addView(hs);
        markScenario();

        scroll = new ScrollView(this);
        list = column();
        hint = text("«گفتگوی خودکار»: هر دو نفر راحت حرف بزنند؛ زبان خودکار تشخیص داده می‌شود.\n\n"
                + "دکمه‌های «فارسی» و «한국어»: ترجمهٔ جمله‌به‌جمله.", 15, MUTED);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(dp(20), dp(70), dp(20), 0);
        list.addView(hint);

        live = column();
        live.setPadding(dp(14), dp(12), dp(14), dp(12));
        liveSrc = text("", 15, MUTED);
        liveDst = text("", 21, TEXT);
        live.addView(liveSrc);
        live.addView(liveDst);
        live.setVisibility(View.GONE);
        list.addView(live, spaced());
        scroll.addView(list);
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        level = new LevelView(this, GO1);
        page.addView(level, new LinearLayout.LayoutParams(-1, dp(34)));

        btnAuto = button("گفتگوی خودکار", GO1, GO2);
        btnAuto.setOnClickListener(v -> tap(Engine.AUTO));
        page.addView(btnAuto, new LinearLayout.LayoutParams(-1, dp(58)));

        LinearLayout two = row();
        btnFa = button("🎤 فارسی", FA1, FA2);
        btnKo = button("🎤 한국어", KO1, KO2);
        btnFa.setOnClickListener(v -> tap(Engine.FROM_FA));
        btnKo.setOnClickListener(v -> tap(Engine.FROM_KO));
        LinearLayout.LayoutParams a = new LinearLayout.LayoutParams(0, dp(72), 1);
        a.setMargins(0, dp(10), dp(5), dp(6));
        LinearLayout.LayoutParams b = new LinearLayout.LayoutParams(0, dp(72), 1);
        b.setMargins(dp(5), dp(10), 0, dp(6));
        two.addView(btnFa, a);
        two.addView(btnKo, b);
        two.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        page.addView(two);
        return page;
    }

    /** Phone on the table between two people: the upper half faces the Korean speaker. */
    private View buildFace() {
        face = column();
        face.setBackgroundColor(BG);
        face.setVisibility(View.GONE);
        face.setClickable(true);

        faceTop = text("말씀하세요", 28, TEXT);
        faceBottom = text("صحبت کنید", 28, TEXT);
        TextView ko = button("한국어로 말하기", KO1, KO2);
        TextView fa = button("فارسی حرف بزنم", FA1, FA2);
        ko.setOnClickListener(v -> tap(Engine.FROM_KO));
        fa.setOnClickListener(v -> tap(Engine.FROM_FA));

        LinearLayout upper = half(faceTop, ko);
        upper.setRotation(180);
        face.addView(upper, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout middle = row();
        TextView auto = chip("خودکار / 자동");
        auto.setOnClickListener(v -> tap(Engine.AUTO));
        TextView close = chip("بستن ✕");
        close.setOnClickListener(v -> face.setVisibility(View.GONE));
        middle.setGravity(Gravity.CENTER);
        middle.addView(auto);
        middle.addView(close);
        face.addView(middle);
        face.addView(half(faceBottom, fa), new LinearLayout.LayoutParams(-1, 0, 1));
        return face;
    }

    private LinearLayout half(TextView words, TextView mic) {
        LinearLayout h = column();
        h.setPadding(dp(18), dp(12), dp(18), dp(12));
        words.setGravity(Gravity.CENTER);
        ScrollView s = new ScrollView(this);
        s.setFillViewport(true);
        s.addView(words);
        h.addView(s, new LinearLayout.LayoutParams(-1, 0, 1));
        h.addView(mic, new LinearLayout.LayoutParams(-1, dp(60)));
        return h;
    }

    private View buildType() {
        ScrollView s = new ScrollView(this);
        LinearLayout page = column();
        page.setPadding(dp(14), dp(8), dp(14), dp(14));
        EditText in = field("متن فارسی یا کره‌ای را بنویسید…", "");
        in.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        in.setMinLines(4);
        in.setGravity(Gravity.TOP);
        page.addView(in, spaced());
        TextView go = button("ترجمه", GO1, GO2);
        page.addView(go, new LinearLayout.LayoutParams(-1, dp(54)));
        TextView out = text("", 21, TEXT);
        out.setPadding(dp(14), dp(14), dp(14), dp(14));
        out.setBackground(box(CARD, 18, LINE));
        out.setOnClickListener(v -> copy(out.getText().toString()));
        page.addView(out, spaced());
        go.setOnClickListener(v -> {
            String t = in.getText().toString().trim();
            if (t.isEmpty() || needKey()) return;
            out.setText("…");
            String tone = Scenarios.koreanRule(prefs.tone()) + " " + Scenarios.persianRule(prefs.tone()) + " "
                    + prefs.current().prompt();
            String terms = prefs.glossary().isEmpty() ? "" : " Keep these names and terms exactly: " + prefs.glossary() + ".";
            String sys = "You are an expert professional translator between Korean and Persian (Farsi). "
                    + "If the text is Korean, translate it into Persian; if it is Persian, translate it into Korean. "
                    + "Translate the exact meaning and intent naturally, as a native speaker would write it, never "
                    + "word-for-word; keep names, numbers and units exactly; do not add or omit anything. " + tone
                    + terms + " Output the translation only" + (prefs.showEnglish()
                    ? ", then on a new line its English translation." : ".");
            TextAi.Callback show = new TextAi.Callback() {
                @Override
                public void onResult(String r) { out.setText(r); }

                @Override
                public void onError(String m) { out.setText(m); }
            };
            if (!prefs.claudeKey().isEmpty()) ai.claude(prefs.claudeKey(), sys, t, show);
            else ai.ask(prefs.geminiKey(), sys, t, show);
        });
        s.addView(page);
        return s;
    }

    private View buildSettings() {
        ScrollView s = new ScrollView(this);
        LinearLayout page = column();
        page.setPadding(dp(14), dp(8), dp(14), dp(14));

        page.addView(text("کلید Gemini API (از aistudio.google.com)", 14, MUTED));
        EditText key = field("AIza…", prefs.geminiKey());
        key.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        page.addView(key, spaced());
        page.addView(text("نام‌ها و اصطلاحات (اختیاری) — مثلاً: عدنان، دانشگاه گیونگسانگ، 항공우주공학과", 14, MUTED));
        EditText terms = field("نام افراد، مکان‌ها، اصطلاحات رشته…", prefs.glossary());
        page.addView(terms, spaced());
        page.addView(text("کلید Claude API (اختیاری و پولی) — اگر وارد کنید، ترجمهٔ نهایی را Claude می‌نویسد", 14, MUTED));
        EditText claude = field("sk-ant-… (اختیاری)", prefs.claudeKey());
        claude.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        page.addView(claude, spaced());
        TextView save = button("ذخیره", GO1, GO2);
        save.setOnClickListener(v -> {
            prefs.setGeminiKey(key.getText().toString());
            prefs.setGlossary(terms.getText().toString());
            prefs.setClaudeKey(claude.getText().toString());
            ai.prepare(prefs.geminiKey());
            engine.stop();
            engine.disconnect();
            toast("ذخیره شد");
            show(0);
        });
        page.addView(save, new LinearLayout.LayoutParams(-1, dp(52)));

        page.addView(toggle("دقت بالا (هر جمله دوباره و با دقت ترجمه می‌شود؛ حدود ۲ ثانیه کندتر)",
                prefs.accurate(), prefs::setAccurate), spaced());
        TextView tone = chip("");
        Runnable toneLabel = () -> tone.setText("سطح گفتار کره‌ای: " + Scenarios.TONE_NAMES[prefs.tone()]);
        toneLabel.run();
        tone.setOnClickListener(v -> {
            prefs.setTone((prefs.tone() + 1) % 3);
            toneLabel.run();
            engine.stop();
            engine.disconnect();
        });
        page.addView(tone, spaced());
        page.addView(toggle("پخش صدای ترجمه", prefs.autoSpeak(), prefs::setAutoSpeak), spaced());
        page.addView(toggle("نمایش انگلیسی برای کنترل", prefs.showEnglish(), prefs::setShowEnglish), spaced());

        TextView pause = chip("");
        Runnable label = () -> pause.setText("مکث برای پایان صحبت: "
                + (prefs.pauseMs() == 600 ? "کوتاه (سریع‌تر)" : prefs.pauseMs() == 900 ? "متوسط" : "بلند (کمتر قطع می‌کند)"));
        label.run();
        pause.setOnClickListener(v -> {
            prefs.setPauseMs(prefs.pauseMs() == 600 ? 900 : prefs.pauseMs() == 900 ? 1500 : 600);
            label.run();
        });
        page.addView(pause, spaced());
        page.addView(text("صدا برای ترجمه به سرور گوگل فرستاده می‌شود. در طرح رایگان، گوگل ممکن است از آن برای بهبود "
                + "محصولاتش استفاده کند. این نسخه به اینترنت نیاز دارد.", 13, MUTED), spaced());
        s.addView(page);
        return s;
    }

    private interface Toggled {
        void set(boolean on);
    }

    private TextView toggle(String name, boolean initial, Toggled t) {
        TextView v = chip("");
        final boolean[] on = {initial};
        v.setText(name + (on[0] ? "   ✓ روشن" : "   ✗ خاموش"));
        v.setOnClickListener(x -> {
            on[0] = !on[0];
            v.setText(name + (on[0] ? "   ✓ روشن" : "   ✗ خاموش"));
            t.set(on[0]);
        });
        return v;
    }

    private void show(int page) {
        if (page != 0) engine.stop();
        for (int i = 0; i < 3; i++) {
            pages[i].setVisibility(i == page ? View.VISIBLE : View.GONE);
            tabs[i].setTextColor(i == page ? TEXT : MUTED);
            tabs[i].setTypeface(i == page ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        }
    }

    // ---------------------------------------------------------------- actions

    private boolean needKey() {
        if (!prefs.geminiKey().isEmpty()) return false;
        face.setVisibility(View.GONE);
        show(2);
        toast("اول کلید Gemini را وارد کنید");
        return true;
    }

    private void tap(int mode) {
        if (needKey()) return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingMode = mode;
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
            return;
        }
        live.setVisibility(View.GONE);
        if (engine.speaking()) engine.stopSpeaking();
        if (engine.running() && engine.mode() == mode) {
            if (mode == Engine.AUTO || engine.draining()) engine.stop();
            else engine.finishSentence();
        } else {
            engine.start(mode);                       // switching direction is immediate
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        if (code != REQ_MIC) return;
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED && pendingMode >= 0) tap(pendingMode);
        else toast("بدون اجازهٔ میکروفون، ترجمهٔ صوتی ممکن نیست");
        pendingMode = -1;
    }

    // ---------------------------------------------------------------- engine events

    @Override
    public void onState() {
        if (status == null) return;
        boolean on = engine.running();
        int m = engine.mode();
        btnAuto.setText(on && m == Engine.AUTO ? "توقف" : "گفتگوی خودکار");
        btnFa.setText(on && m == Engine.FROM_FA ? "■ تمام شد" : "🎤 فارسی");
        btnKo.setText(on && m == Engine.FROM_KO ? "■ 끝" : "🎤 한국어");
        String s;
        if (engine.speaking()) s = "🔊 پخش ترجمه…";
        else if (engine.refining()) s = "در حال دقیق‌تر کردن ترجمه…";
        else if (!on) s = "آماده";
        else if (engine.draining()) s = "در حال ترجمه…";
        else if (engine.connecting()) s = "در حال اتصال… می‌توانید حرف بزنید";
        else s = m == Engine.AUTO ? "گوش می‌دهم (فارسی / 한국어)" : m == Engine.FROM_FA ? "فارسی بگویید…" : "한국어로 말씀하세요…";
        status.setText(s);
        level.setColor(on && m == Engine.FROM_FA ? FA1 : on && m == Engine.FROM_KO ? KO1 : GO1);
        if (!on) {
            level.clear();
            live.setVisibility(View.GONE);
        }
        if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    @Override
    public void onLive(int ch, String source, String translation) {
        hint.setVisibility(View.GONE);
        live.setBackground(box(ch == Turns.KO ? FA_BG : KO_BG, 20, LINE));
        liveSrc.setText(source);
        liveDst.setText(translation.isEmpty() ? "…" : translation);
        live.setVisibility(View.VISIBLE);
        if (!translation.isEmpty()) (ch == Turns.FA ? faceBottom : faceTop).setText(translation);
        scrollDown();
    }

    @Override
    public void onTurn(Turns.Turn t) {
        boolean persianSpeaker = t.channel == Turns.KO;
        hint.setVisibility(View.GONE);
        live.setVisibility(View.GONE);

        LinearLayout card = column();
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        card.setBackground(box(persianSpeaker ? FA_BG : KO_BG, 20, persianSpeaker ? 0xFF6B4A1E : 0xFF2C4380));
        TextView src = text(t.source, 15, MUTED);
        TextView dst = text(t.translation, 22, TEXT);
        TextView en = text("", 13, MUTED);
        en.setTextDirection(View.TEXT_DIRECTION_LTR);
        en.setVisibility(View.GONE);
        TextView badge = text("⏳ در حال دقیق‌تر کردن ترجمه…", 12, persianSpeaker ? FA1 : KO1);
        badge.setVisibility(t.refining ? View.VISIBLE : View.GONE);
        if (t.refining) dst.setAlpha(0.55f);
        card.addView(src);
        card.addView(dst);
        card.addView(en);
        card.addView(badge);

        LinearLayout actions = row();
        TextView play = chip("🔊 پخش");
        play.setOnClickListener(v -> {
            if (t.spoken != null || t.audio.length > 0) engine.replay(t.spoken != null ? t.spoken : t.audio);
            else if (speakText(t.translation, t.channel == Turns.KO)) engine.muteFor(t.translation);
        });
        TextView copy = chip("کپی");
        copy.setOnClickListener(v -> copy(t.translation));
        actions.addView(play);
        actions.addView(copy);
        card.addView(actions);
        t.view = new TextView[]{src, dst, en, badge};
        list.addView(card, list.indexOfChild(live), spaced());
        if (list.getChildCount() > 62) list.removeViewAt(1);    // keep memory use flat
        showFace(t);
        scrollDown();

        if (!t.refining && prefs.showEnglish()) {
            ai.ask(prefs.geminiKey(), "Translate into English. Output the translation only.",
                    t.source.isEmpty() ? t.translation : t.source, new TextAi.Callback() {
                        @Override
                        public void onResult(String r) {
                            en.setText(r);
                            en.setVisibility(View.VISIBLE);
                        }

                        @Override
                        public void onError(String m) { }
                    });
        }
    }

    @Override
    public void onRefined(Turns.Turn t) {
        if (!(t.view instanceof TextView[])) return;
        TextView[] v = (TextView[]) t.view;
        v[0].setText(t.source);
        v[1].setText(t.translation);
        v[1].setAlpha(1f);
        if (prefs.showEnglish() && !t.english.isEmpty()) {
            v[2].setText(t.english);
            v[2].setVisibility(View.VISIBLE);
        }
        v[3].setText(t.refined ? "✓ ترجمهٔ دقیق" : "ترجمهٔ سریع (اصلاح دقیق انجام نشد)");
        showFace(t);
    }

    private void showFace(Turns.Turn t) {
        boolean persianSpeaker = t.channel == Turns.KO;
        (persianSpeaker ? faceTop : faceBottom).setText(t.translation);
        (persianSpeaker ? faceBottom : faceTop).setText(t.source);
    }

    @Override
    public void onLevel(float v) {
        level.push(v);
    }

    @Override
    public void onError(String message) {
        status.setText(message);
        toast(message);
    }

    @Override
    protected void onPause() {
        super.onPause();
        engine.stop();
        engine.stopSpeaking();
        engine.disconnect();
    }

    private void markScenario() {
        for (int i = 0; i < scenarioChips.length; i++) {
            boolean on = i == prefs.scenario();
            scenarioChips[i].setBackground(on ? ripple(gradient(GO1, GO2, dp(18))) : ripple(box(CARD, 18, LINE)));
            scenarioChips[i].setTypeface(on ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        }
    }

    /** Ready, checked phrases for the chosen situation: tap one and it is shown and spoken in Korean. */
    private void showPhrases() {
        Scenarios.Scenario sc = prefs.current();
        String[] items = new String[sc.phrases.length];
        for (int i = 0; i < items.length; i++) items[i] = sc.phrases[i][0] + "\n" + sc.phrases[i][1];
        new android.app.AlertDialog.Builder(this)
                .setTitle(sc.name)
                .setItems(items, (d, i) -> sayPhrase(sc.phrases[i][0], sc.phrases[i][1]))
                .setNegativeButton("بستن", null)
                .show();
    }

    private void sayPhrase(String fa, String ko) {
        engine.stop();
        Turns.Turn t = new Turns.Turn(Turns.KO, fa, ko, new byte[0]);
        t.refined = true;
        onTurn(t);
        ((TextView[]) t.view)[3].setText("✓ جملهٔ آماده");
        ((TextView[]) t.view)[3].setVisibility(View.VISIBLE);
        if (!prefs.autoSpeak()) return;
        if (prefs.geminiKey().isEmpty()) {
            speakText(ko, true);
            return;
        }
        ai.speak(prefs.geminiKey(), ko, new TextAi.Speech() {
            @Override
            public void onResult(byte[] pcm) {
                t.spoken = pcm;
                engine.replay(pcm);
            }

            @Override
            public void onError(String m) {
                if (!speakText(ko, true)) toast("صدای کره‌ای در دسترس نیست؛ متن را نشان دهید");
            }
        });
    }

    @Override
    public boolean speakText(String text, boolean korean) {
        if (!phoneVoiceReady || phoneVoice == null) return false;
        java.util.Locale l = korean ? java.util.Locale.KOREA : new java.util.Locale("fa", "IR");
        if (phoneVoice.isLanguageAvailable(l) < android.speech.tts.TextToSpeech.LANG_AVAILABLE) return false;
        phoneVoice.setLanguage(l);
        phoneVoice.speak(text, android.speech.tts.TextToSpeech.QUEUE_FLUSH, null, "pol");
        return true;
    }

    @Override
    protected void onDestroy() {
        if (phoneVoice != null) phoneVoice.shutdown();
        engine.release();
        ai.close();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (face.getVisibility() == View.VISIBLE) face.setVisibility(View.GONE);
        else super.onBackPressed();
    }

    // ---------------------------------------------------------------- views

    private void scrollDown() {
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    private LinearLayout.LayoutParams spaced() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.setMargins(0, dp(6), 0, dp(6));
        return p;
    }

    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
        return t;
    }

    private TextView chip(String s) {
        TextView t = text(s, 14, TEXT);
        t.setPadding(dp(14), dp(10), dp(14), dp(10));
        t.setBackground(ripple(box(CARD, 18, LINE)));
        return t;
    }

    private TextView button(String s, int from, int to) {
        TextView t = text(s, 17, 0xFFFFFFFF);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setGravity(Gravity.CENTER);
        t.setBackground(ripple(gradient(from, to, dp(24))));
        return t;
    }

    private EditText field(String hintText, String value) {
        EditText e = new EditText(this);
        e.setHint(hintText);
        e.setText(value);
        e.setTextColor(TEXT);
        e.setHintTextColor(MUTED);
        e.setPadding(dp(14), dp(12), dp(14), dp(12));
        e.setBackground(box(CARD, 16, LINE));
        return e;
    }

    private GradientDrawable box(int fill, int radius, int stroke) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(radius));
        g.setStroke(dp(1), stroke);
        return g;
    }

    private static GradientDrawable gradient(int from, int to, int radiusPx) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{from, to});
        g.setCornerRadius(radiusPx);
        return g;
    }

    private static Drawable ripple(Drawable d) {
        return new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), d, null);
    }

    private void copy(String s) {
        ClipboardManager c = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (c == null || s.isEmpty()) return;
        c.setPrimaryClip(ClipData.newPlainText("pol", s));
        toast("کپی شد");
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }
}
