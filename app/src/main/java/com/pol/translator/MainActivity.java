package com.pol.translator;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Collections;

public class MainActivity extends Activity implements Conversation.Screen {

    private static final int BG = 0xFF0B1020, CARD = 0xFF151C30, LINE = 0xFF27314D,
            TEXT = 0xFFF4F6FB, MUTED = 0xFF98A2BF,
            FA1 = 0xFFF59E0B, FA2 = 0xFFEF6C3B, FA_BG = 0xFF2A1D12,
            KO1 = 0xFF4F8CFF, KO2 = 0xFF7C5CFF, KO_BG = 0xFF131F40,
            GO1 = 0xFF22C55E, GO2 = 0xFF0EA5A4;
    private static final int REQ_MIC = 7;

    private Prefs prefs;
    private Claude claude;
    private PhoneTranslator phone;
    private OnlineTranslator online;
    private Gemini gemini;
    private TextView offer;
    private boolean scrolling;
    private Conversation.Translator translator;
    private TextView banner;
    private Conversation engine;
    private PhoneEars ears;
    private PhoneVoice voice;

    private final View[] pages = new View[3];
    private final TextView[] tabs = new TextView[3];
    private final TextView[] scenarioChips = new TextView[Scenarios.ALL.length];
    private LinearLayout list, live, face;
    private ScrollView scroll;
    private TextView status, who, hint, liveSrc, btnAuto, btnFa, btnKo, faceTop, faceBottom, faceKo, faceFa, faceAuto;
    private LevelView level;
    private int pendingMode = -1;
    private Runnable typing;

    private abstract static class Answer implements Conversation.Translator.Callback {
        @Override
        public void onProgress(String translation) { }

        @Override
        public void onDetails(String english, String corrected) { }
    }

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        prefs = new Prefs(this);
        claude = new Claude(prefs);
        voice = new PhoneVoice(this);
        ears = new PhoneEars(this, prefs::hints, v -> level.push(v));
        Handler clock = new Handler(Looper.getMainLooper());
        phone = new PhoneTranslator(prefs);
        PhoneTranslator.Status note = m -> {
            banner.setText(m);
            banner.setVisibility(m.isEmpty() ? View.GONE : View.VISIBLE);
        };
        online = new OnlineTranslator(prefs, phone, note);
        gemini = new Gemini(prefs, online, note);
        translator = (fromPersian, text, system, user, cb) ->
                (prefs.engine() == Prefs.CLAUDE ? claude : prefs.engine() == Prefs.GEMINI ? gemini : online).translate(fromPersian, text, system, user, cb);
        engine = new Conversation(ears, voice, translator, new Conversation.Timer() {
            @Override
            public long now() {
                return android.os.SystemClock.elapsedRealtime();
            }

            @Override
            public void in(long ms, Runnable r) {
                clock.postDelayed(r, ms);
            }

            @Override
            public void cancel(Runnable r) {
                clock.removeCallbacks(r);
            }
        }, prefs, this);
        ears.connect(engine);

        FrameLayout root = new FrameLayout(this);
        root.setBackground(gradient(0xFF0B1020, 0xFF111A33, 0));
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);

        LinearLayout app = column();
        TextView title = text("پُل  ·  다리", 22, TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(dp(18), dp(12), dp(18), dp(6));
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
        show(0);
        phone.prepare();
        onState();
    }

    // ---------------------------------------------------------------- pages

    private View buildTalk() {
        LinearLayout page = column();
        page.setPadding(dp(14), 0, dp(14), 0);

        LinearLayout top = row();
        status = text("", 13, MUTED);
        top.addView(status, new LinearLayout.LayoutParams(0, -2, 1));
        TextView phrases = chip("💬 جمله‌های آماده");
        phrases.setOnClickListener(v -> showPhrases());
        top.addView(phrases, gap());
        TextView faceBtn = chip("رو‌در‌رو");
        faceBtn.setOnClickListener(v -> face.setVisibility(View.VISIBLE));
        top.addView(faceBtn, gap());
        TextView clear = chip("🗑");
        clear.setContentDescription("پاک کردن همهٔ گفتگو");
        clear.setOnClickListener(v -> askClear());
        top.addView(clear, gap());
        page.addView(top);

        banner = text("", 13, FA1);
        banner.setVisibility(View.GONE);
        banner.setOnClickListener(v -> show(2));
        page.addView(banner, spaced());
        offer = chip("⚡ کلید رایگان Gemini شما روی گوشی هست. برای ترجمهٔ سریع‌تر و دقیق‌تر اینجا بزنید.");
        offer.setOnClickListener(v -> {
            engine.stop();
            prefs.setEngine(Prefs.GEMINI);
            recreate();
        });
        offer.setVisibility(prefs.engine() == Prefs.FREE && !prefs.geminiKey().isEmpty() ? View.VISIBLE : View.GONE);
        page.addView(offer, spaced());

        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout sc = row();
        for (int i = 0; i < Scenarios.ALL.length; i++) {
            final int k = i;
            scenarioChips[i] = chip(Scenarios.ALL[i].name);
            scenarioChips[i].setOnClickListener(v -> {
                prefs.setScenario(k);
                markScenario();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.setMargins(dp(3), dp(6), dp(3), dp(4));
            sc.addView(scenarioChips[i], lp);
        }
        hs.addView(sc);
        page.addView(hs);
        markScenario();

        scroll = new ScrollView(this);
        list = column();
        hint = text("«گفتگوی خودکار»: نفر اول حرف می‌زند، ترجمه خوانده می‌شود، بعد نوبت نفر دوم است.\n\n"
                + "دکمه‌های «فارسی» و «한국어»: یک جمله در هر بار. برای پایان، دوباره بزنید یا ساکت بمانید.", 15, MUTED);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(dp(20), dp(50), dp(20), 0);
        list.addView(hint);
        live = column();
        live.setPadding(dp(14), dp(12), dp(14), dp(12));
        liveSrc = text("", 18, TEXT);
        live.addView(liveSrc);
        live.setVisibility(View.GONE);
        list.addView(live, spaced());
        scroll.addView(list);
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout meter = row();
        who = chip("");
        who.setOnClickListener(v -> engine.flip());
        meter.addView(who);
        level = new LevelView(this, GO1);
        meter.addView(level, new LinearLayout.LayoutParams(0, dp(34), 1));
        page.addView(meter);

        btnAuto = button("گفتگوی خودکار", GO1, GO2);
        btnAuto.setOnClickListener(v -> tap(Conversation.AUTO));
        page.addView(btnAuto, new LinearLayout.LayoutParams(-1, dp(56)));

        LinearLayout two = row();
        two.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        btnFa = button("", FA1, FA2);
        btnKo = button("", KO1, KO2);
        btnFa.setOnClickListener(v -> tap(Conversation.FROM_FA));
        btnKo.setOnClickListener(v -> tap(Conversation.FROM_KO));
        LinearLayout.LayoutParams a = new LinearLayout.LayoutParams(0, dp(70), 1);
        a.setMargins(0, dp(10), dp(5), dp(6));
        LinearLayout.LayoutParams b = new LinearLayout.LayoutParams(0, dp(70), 1);
        b.setMargins(dp(5), dp(10), 0, dp(6));
        two.addView(btnFa, a);
        two.addView(btnKo, b);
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
        ko.setOnClickListener(v -> tap(Conversation.FROM_KO));
        fa.setOnClickListener(v -> tap(Conversation.FROM_FA));
        faceKo = ko;
        faceFa = fa;
        LinearLayout upper = half(faceTop, ko);
        upper.setRotation(180);
        face.addView(upper, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout middle = row();
        middle.setGravity(Gravity.CENTER);
        TextView auto = chip("خودکار / 자동");
        auto.setOnClickListener(v -> tap(Conversation.AUTO));
        faceAuto = auto;
        TextView close = chip("بستن ✕");
        close.setOnClickListener(v -> face.setVisibility(View.GONE));
        middle.addView(auto, gap());
        middle.addView(close, gap());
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
        page.addView(out, spaced());
        TextView en = text("", 14, MUTED);
        en.setTextDirection(View.TEXT_DIRECTION_LTR);
        page.addView(en);
        LinearLayout actions = row();
        TextView play = chip("🔊 پخش");
        TextView copy = chip("کپی");
        actions.addView(play, gap());
        actions.addView(copy, gap());
        page.addView(actions, spaced());
        final boolean[] toKorean = {true};
        copy.setOnClickListener(v -> copy(out.getText().toString()));
        play.setOnClickListener(v -> {
            if (!engine.replay(out.getText().toString(), toKorean[0])) toast("صدای این زبان روی گوشی نصب نیست");
        });
        go.setOnClickListener(v -> {
            String t = in.getText().toString().trim();
            if (t.isEmpty() || needKey()) return;
            Boolean p = Script.isPersian(t);
            boolean persian = p == null || p;
            toKorean[0] = persian;
            out.setText("…");
            en.setText("");
            if (typing != null) typing.run();
            typing = translator.translate(persian, t, prefs.system(persian), Prompts.user(Collections.emptyList(), t, "", persian),
                    new Answer() {
                        @Override
                        public void onProgress(String translation) {
                            out.setText(translation);
                        }

                        @Override
                        public void onTranslation(int status, String translation) {
                            out.setText(status == Reply.OK || status == Reply.ROUGH ? translation : "معنی متن روشن نبود؛ کمی کامل‌تر بنویسید.");
                        }

                        @Override
                        public void onDetails(String english, String corrected) {
                            en.setText(prefs.showEnglish() ? english : "");
                        }

                        @Override
                        public void onError(String m) {
                            out.setText(m);
                        }
                    });
        });
        s.addView(page);
        return s;
    }

    private View buildSettings() {
        ScrollView s = new ScrollView(this);
        LinearLayout page = column();
        page.setPadding(dp(14), dp(8), dp(14), dp(14));

        LinearLayout paid = column();
        LinearLayout free = column();
        free.addView(text("ایمیل (اختیاری): سهمیهٔ روزانه را از ۵ هزار به ۵۰ هزار حرف می‌رساند", 14, MUTED));
        EditText email = field("name@example.com", prefs.email());
        email.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        free.addView(email, spaced());
        TextView who2 = chip("");
        LinearLayout google = column();
        google.addView(text("کلید Gemini (رایگان، بدون کارت بانکی، از aistudio.google.com/apikey)", 14, MUTED));
        EditText gkey = field("AIza…", prefs.geminiKey());
        gkey.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        google.addView(gkey, spaced());
        String[] engines = {"رایگان بدون کلید", "Gemini با کلید رایگان — سریع‌تر و دقیق‌تر", "Claude (کلید و اعتبار پولی)"};
        Runnable engineLabel = () -> {
            int e = prefs.engine();
            who2.setText("موتور ترجمه: " + engines[e]);
            free.setVisibility(e == Prefs.FREE ? View.VISIBLE : View.GONE);
            google.setVisibility(e == Prefs.GEMINI ? View.VISIBLE : View.GONE);
            paid.setVisibility(e == Prefs.CLAUDE ? View.VISIBLE : View.GONE);
        };
        engineLabel.run();
        who2.setOnClickListener(v -> {
            engine.stop();
            prefs.setEngine((prefs.engine() + 1) % 3);
            engineLabel.run();
            offer.setVisibility(View.GONE);
        });
        page.addView(who2, spaced());
        paid.addView(text("کلید Claude API (از console.anthropic.com)", 14, MUTED));
        EditText key = field("sk-ant-…", prefs.claudeKey());
        key.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        paid.addView(key, spaced());
        page.addView(paid);
        page.addView(free);
        page.addView(google);
        page.addView(text("نام‌ها و اصطلاحات (اختیاری) — مثلاً: عدنان = 아드난، ماخ = 마하", 14, MUTED));
        EditText terms = field("نام افراد، مکان‌ها، اصطلاحات رشته…", prefs.glossary());
        page.addView(terms, spaced());
        TextView save = button("ذخیره", GO1, GO2);
        save.setOnClickListener(v -> {
            prefs.setClaudeKey(key.getText().toString());
            prefs.setGlossary(terms.getText().toString());
            prefs.setEmail(email.getText().toString());
            prefs.setGeminiKey(gkey.getText().toString());
            toast("ذخیره شد");
            show(0);
        });
        page.addView(save, new LinearLayout.LayoutParams(-1, dp(52)));

        TextView tone = chip("");
        Runnable toneLabel = () -> tone.setText("سطح گفتار کره‌ای: " + Scenarios.TONE_NAMES[prefs.tone()]);
        toneLabel.run();
        tone.setOnClickListener(v -> {
            prefs.setTone((prefs.tone() + 1) % 3);
            toneLabel.run();
        });
        page.addView(tone, spaced());
        TextView quality = chip("");
        Runnable qualityLabel = () -> quality.setText("مدل ترجمه: " + Claude.NAMES[prefs.quality()]);
        qualityLabel.run();
        quality.setOnClickListener(v -> {
            prefs.setQuality((prefs.quality() + 1) % 3);
            qualityLabel.run();
        });
        paid.addView(quality, spaced());
        page.addView(toggle("خواندن ترجمه با صدای گوشی", prefs.autoSpeak(), prefs::setAutoSpeak), spaced());
        page.addView(toggle("نمایش انگلیسی برای کنترل", prefs.showEnglish(), prefs::setShowEnglish), spaced());

        TextView pause = chip("");
        Runnable label = () -> pause.setText("صبر بعد از مکث گوینده: "
                + (prefs.pauseMs() == 800 ? "کوتاه (سریع‌تر)" : prefs.pauseMs() == 1200 ? "متوسط" : "بلند (برای مکث‌های طولانی)"));
        label.run();
        pause.setOnClickListener(v -> {
            prefs.setPauseMs(prefs.pauseMs() == 800 ? 1200 : prefs.pauseMs() == 1200 ? 2200 : 800);
            label.run();
        });
        page.addView(pause, spaced());

        TextView check = chip("🔍 بررسی ترجمه، تشخیص گفتار و صدای گوشی");
        TextView report = text("", 13, MUTED);
        check.setOnClickListener(v -> {
            prefs.setClaudeKey(key.getText().toString());
            prefs.setGeminiKey(gkey.getText().toString());
            String state = "شنیدن: " + ears.describe()
                    + "\nصدای کره‌ای: " + (voice.has(true) ? "✓" : "✗ نصب نیست؛ دکمهٔ زیر را بزنید")
                    + "\nصدای فارسی: " + (voice.has(false) ? "✓" : "✗ نصب نیست؛ ترجمهٔ فارسی فقط نوشته می‌شود");
            report.setText(state + "\nترجمه: …");
            long t0 = System.currentTimeMillis();
            translator.translate(true, "جلسه فردا ساعت ده است", prefs.system(true), Prompts.user(Collections.emptyList(), "جلسه فردا ساعت ده است", "", true),
                    new Answer() {
                        @Override
                        public void onTranslation(int status, String translation) {
                            report.setText(state + "\nترجمه: ✓ " + translation + "  ("
                                    + (System.currentTimeMillis() - t0) / 100 / 10.0 + " ثانیه)");
                        }

                        @Override
                        public void onError(String m) {
                            report.setText(state + "\nترجمه: ✗ " + m);
                        }
                    });
        });
        page.addView(check, spaced());
        page.addView(report);
        TextView install = chip("🔈 نصب صداهای گوشی (تنظیمات تبدیل متن به گفتار)");
        install.setOnClickListener(v -> {
            for (String action : new String[]{"com.android.settings.TTS_SETTINGS", android.provider.Settings.ACTION_SETTINGS}) {
                try {
                    startActivity(new Intent(action));
                    return;
                } catch (Exception ignored) {
                    // this phone has no such page: open the general settings
                }
            }
        });
        page.addView(install, spaced());
        TextView forget = chip("🗑 پاک کردن همهٔ گفتگو");
        forget.setOnClickListener(v -> askClear());
        page.addView(forget, spaced());
        page.addView(text("شنیدن با سرویس گفتار رایگان گوشی (Google) و خواندن با صدای گوشی انجام می‌شود؛ "
                + "در حالت رایگان، متن جمله‌ها برای ترجمه به سرویس MyMemory فرستاده می‌شود؛ حرف‌های محرمانه را با آن ترجمه نکنید. "
                + "بدون اینترنت، مترجم گوگل روی گوشی (Google Translate) کمک می‌کند که کم‌دقت است. Gemini با کلید رایگان، متن‌ها را به گوگل می‌فرستد و گوگل ممکن است از آن‌ها برای بهبود محصولاتش استفاده کند. "
                + "Claude از حساب API شما هزینه برمی‌دارد.", 13, MUTED), spaced());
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

    private void askClear() {
        new AlertDialog.Builder(this)
                .setMessage("همهٔ گفتگوها پاک شود؟")
                .setPositiveButton("پاک کن", (d, i) -> clearAll())
                .setNegativeButton("نه", null)
                .show();
    }

    /** Removes every card, and what was said so far from the context for the next translations. */
    private void clearAll() {
        engine.forget();
        while (list.getChildCount() > 2) list.removeViewAt(1);
        hint.setVisibility(View.VISIBLE);
        faceTop.setText("말씀하세요");
        faceBottom.setText("صحبت کنید");
        toast("همهٔ گفتگو پاک شد");
    }

    private void markScenario() {
        for (int i = 0; i < scenarioChips.length; i++) {
            boolean on = i == prefs.scenario();
            scenarioChips[i].setBackground(on ? ripple(gradient(GO1, GO2, dp(18))) : ripple(box(CARD, 18, LINE)));
            scenarioChips[i].setTypeface(on ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        }
    }

    // ---------------------------------------------------------------- actions

    private boolean needKey() {
        if (prefs.engine() == Prefs.FREE || prefs.engine() == Prefs.CLAUDE && !prefs.claudeKey().isEmpty()
                || prefs.engine() == Prefs.GEMINI && !prefs.geminiKey().isEmpty()) return false;
        face.setVisibility(View.GONE);
        show(2);
        toast("اول کلید را وارد کنید یا موتور رایگان بدون کلید را انتخاب کنید");
        return true;
    }

    private void tap(int mode) {
        if (needKey()) return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingMode = mode;
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
            return;
        }
        if (engine.running() && engine.mode() == mode) {
            if (mode == Conversation.AUTO) engine.stop();
            else engine.finish();
        } else {
            if (prefs.engine() == Prefs.CLAUDE) claude.warmUp();
            if (prefs.engine() == Prefs.GEMINI) gemini.warmUp();
            engine.start(mode);                      // switching language is immediate
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        if (code != REQ_MIC) return;
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED && pendingMode >= 0) tap(pendingMode);
        else toast("بدون اجازهٔ میکروفون، ترجمهٔ صوتی ممکن نیست");
        pendingMode = -1;
    }

    /** Checked, ready phrases for the chosen situation: shown and read aloud in Korean. */
    private void showPhrases() {
        Scenarios.Scenario sc = prefs.current();
        String[] items = new String[sc.phrases.length];
        for (int i = 0; i < items.length; i++) items[i] = sc.phrases[i][0] + "\n" + sc.phrases[i][1];
        new AlertDialog.Builder(this)
                .setTitle(sc.name)
                .setItems(items, (d, i) -> {
                    engine.stop();
                    Conversation.Turn t = new Conversation.Turn(true);
                    t.source = sc.phrases[i][0];
                    t.translation = sc.phrases[i][1];
                    t.ready = true;
                    onTurn(t);
                    if (prefs.autoSpeak() && !engine.replay(t.translation, true)) toast("صدای کره‌ای روی گوشی نصب نیست؛ متن را نشان دهید");
                })
                .setNegativeButton("بستن", null)
                .show();
    }

    // ---------------------------------------------------------------- engine events

    @Override
    public void onState() {
        if (status == null) return;
        boolean on = engine.running();
        int m = engine.mode();
        boolean fa = engine.expectPersian();
        btnAuto.setText(on && m == Conversation.AUTO ? "توقف" : "گفتگوی خودکار");
        btnFa.setText(on && m == Conversation.FROM_FA ? "■ تمام شد" : "🎤 فارسی");
        btnKo.setText(on && m == Conversation.FROM_KO ? "■ 끝" : "🎤 한국어");
        if (face != null) {
            boolean auto = on && m == Conversation.AUTO, hearing = engine.listening();
            faceKo.setText(on && m == Conversation.FROM_KO ? "■ 끝" : auto && hearing && !fa ? "🎤 듣고 있습니다" : "한국어로 말하기");
            faceFa.setText(on && m == Conversation.FROM_FA ? "■ تمام شد" : auto && hearing && fa ? "🎤 گوش می‌دهم" : "فارسی حرف بزنم");
            faceAuto.setText(auto ? "■ توقف / 정지" : "خودکار / 자동");
        }
        String s;
        if (engine.speaking()) s = "🔊 در حال خواندن ترجمه…";
        else if (engine.translating()) s = "در حال ترجمه…";
        else if (engine.listening()) s = fa ? "🎤 گوش می‌دهم — فارسی" : "🎤 듣고 있습니다 — 한국어";
        else s = on ? "…" : "آماده";
        status.setText(s);
        who.setText(fa ? "نوبت: فارسی ⇄" : "차례: 한국어 ⇄");
        who.setVisibility(on && m == Conversation.AUTO ? View.VISIBLE : View.GONE);
        level.setColor(fa ? FA1 : KO1);
        if (!engine.listening()) level.clear();
        if (!on) live.setVisibility(View.GONE);
        if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    @Override
    public void onPartial(boolean persian, String text) {
        hint.setVisibility(View.GONE);
        live.setBackground(box(persian ? FA_BG : KO_BG, 20, LINE));
        liveSrc.setText(text);
        live.setVisibility(View.VISIBLE);
        (persian ? faceBottom : faceTop).setText(text);
        scrollDown();
    }

    @Override
    public void onTurn(Conversation.Turn t) {
        hint.setVisibility(View.GONE);
        live.setVisibility(View.GONE);
        LinearLayout card = column();
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        card.setBackground(box(t.persian ? FA_BG : KO_BG, 20, t.persian ? 0xFF6B4A1E : 0xFF2C4380));
        TextView src = text("", 15, MUTED);
        TextView dst = text("", 22, TEXT);
        TextView en = text("", 13, MUTED);
        en.setTextDirection(View.TEXT_DIRECTION_LTR);
        card.addView(src);
        card.addView(dst);
        card.addView(en);
        LinearLayout actions = row();
        TextView play = chip("🔊 پخش");
        play.setOnClickListener(v -> {
            if (!engine.replay(t.translation, t.persian)) toast("صدای این زبان روی گوشی نصب نیست");
        });
        TextView copy = chip("کپی");
        copy.setOnClickListener(v -> copy(t.translation));
        actions.addView(play, gap());
        actions.addView(copy, gap());
        TextView google = chip("G ترجمهٔ آنلاین");
        google.setOnClickListener(v -> openGoogle(t.shownSource()));
        actions.addView(google, gap());
        card.addView(actions);
        t.view = new TextView[]{src, dst, en};
        list.addView(card, list.indexOfChild(live), spaced());
        if (list.getChildCount() > 42) list.removeViewAt(1);       // keep memory use flat
        onUpdate(t);
    }

    @Override
    public void onUpdate(Conversation.Turn t) {
        if (!(t.view instanceof TextView[])) return;
        TextView[] v = (TextView[]) t.view;
        live.setVisibility(View.GONE);
        v[0].setText(t.shownSource());
        boolean ok = t.ready && (t.status == Reply.OK || t.status == Reply.ROUGH);
        String shown = t.failed ? "✗ " + t.error + "\n↻ برای تلاش دوباره اینجا بزنید"
                : t.ready && !ok ? "زبان یا جمله درست شنیده نشد؛ لطفاً دوباره بگویید.\n잘 들리지 않았습니다. 다시 말씀해 주십시오."
                : t.translation.isEmpty() ? "…" : t.translation;
        v[1].setText(shown);
        v[1].setTextSize(t.failed || t.ready && !ok ? 15 : 22);
        v[1].setAlpha(ok || t.failed ? 1f : 0.6f);
        v[1].setOnClickListener(t.failed ? x -> engine.retry(t) : null);
        v[1].setClickable(t.failed);
        v[2].setText(prefs.showEnglish() || t.english.startsWith("⚠") ? t.english : "");
        v[2].setVisibility(v[2].getText().length() > 0 ? View.VISIBLE : View.GONE);
        if (ok) {
            (t.persian ? faceTop : faceBottom).setText(t.translation);
            (t.persian ? faceBottom : faceTop).setText(t.shownSource());
        } else if (t.ready) {
            faceTop.setText("다시 말씀해 주십시오.");
            faceBottom.setText("لطفاً دوباره بگویید.");
        }
        scrollDown();
    }

    @Override
    public void onMessage(String message) {
        status.setText(message);
        toast(message);
    }

    @Override
    protected void onPause() {
        super.onPause();
        engine.stop();
    }

    @Override
    protected void onDestroy() {
        engine.stop();
        voice.close();
        phone.close();
        online.close();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (face.getVisibility() == View.VISIBLE) face.setVisibility(View.GONE);
        else super.onBackPressed();
    }

    // ---------------------------------------------------------------- views

    private void scrollDown() {
        if (scrolling) return;                         // many updates a second while someone talks
        scrolling = true;
        scroll.postDelayed(() -> {
            scrolling = false;
            scroll.scrollTo(0, Math.max(0, list.getHeight() - scroll.getHeight()));
        }, 60);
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

    private LinearLayout.LayoutParams gap() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
        p.setMargins(dp(3), dp(3), dp(3), dp(3));
        return p;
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

    /** The Google Translate app (online quality) with this sentence. */
    private void openGoogle(String s) {
        try {
            startActivity(new Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain")
                    .setPackage("com.google.android.apps.translate")
                    .putExtra(Intent.EXTRA_PROCESS_TEXT, s).putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true));
        } catch (Exception e) {
            toast("برنامهٔ Google Translate نصب نیست");
        }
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
