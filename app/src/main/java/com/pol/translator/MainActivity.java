package com.pol.translator;

import android.Manifest;
import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Collections;

public class MainActivity extends Activity implements AudioConversation.Screen {

    private static final int REQ_MIC = 7;
    private static final String KEY_PAGE = "https://aistudio.google.com/apikey";

    private Look ui;
    private Prefs prefs;
    private Claude claude;
    private PhoneTranslator phone;
    private OnlineTranslator online;
    private Gemini gemini;
    private Conversation.Translator translator;
    private PhoneEars ears;
    private PhoneVoice voice;
    private Conversation byTurns;          // the phone's recognizer: one language at a time
    private AudioConversation byEar;       // Gemini hears the voices: both languages at once
    private Talk talk;

    private final View[] pages = new View[3];
    private final TextView[] tabNames = new TextView[3];
    private final ImageView[] tabIcons = new ImageView[3];
    private final View[] tabs = new View[3];
    private Glow glow;
    private Orb orb;
    private LinearLayout list, empty, live, face;
    private ScrollView scroll;
    private TextView status, turnChip, banner, place, liveText, faName, koName, faceTop, faceBottom, faceKo, faceFa, faceAuto;
    private View faButton, koButton;
    private boolean scrolling;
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
        ui = new Look(this);
        prefs = new Prefs(this);
        claude = new Claude(prefs);
        voice = new PhoneVoice(this);
        phone = new PhoneTranslator(prefs);
        PhoneTranslator.Status note = m -> {
            banner.setText(m);
            banner.setVisibility(m.isEmpty() ? View.GONE : View.VISIBLE);
        };
        online = new OnlineTranslator(prefs, phone, note);
        gemini = new Gemini(prefs, online, note);
        translator = (fromPersian, text, system, user, cb) ->
                (prefs.engine() == Prefs.CLAUDE ? claude : prefs.engine() == Prefs.GEMINI ? gemini : online)
                        .translate(fromPersian, text, system, user, cb);

        Handler clock = new Handler(Looper.getMainLooper());
        Conversation.Timer timer = new Conversation.Timer() {
            @Override
            public long now() {
                return SystemClock.elapsedRealtime();
            }

            @Override
            public void in(long ms, Runnable r) {
                clock.postDelayed(r, ms);
            }

            @Override
            public void cancel(Runnable r) {
                clock.removeCallbacks(r);
            }
        };
        ears = new PhoneEars(this, prefs::hints, v -> orb.level(v));
        byTurns = new Conversation(ears, voice, translator, timer, prefs, this);
        ears.connect(byTurns);
        Microphone mic = new Microphone();
        byEar = new AudioConversation(mic, voice, gemini, timer, prefs, this);
        mic.connect(new Microphone.Sink() {
            @Override
            public void onFrame(byte[] frame) {
                byEar.feed(frame);
                orb.level(byEar.level());
            }

            @Override
            public void onBroken(String message) {
                byEar.stop();
                onMessage(message);
            }
        });
        pickEngine();

        FrameLayout root = new FrameLayout(this);
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        glow = new Glow(this);
        root.addView(glow);
        LinearLayout app = ui.column();
        FrameLayout content = new FrameLayout(this);
        pages[0] = buildTalk();
        pages[1] = buildType();
        pages[2] = buildSettings();
        for (View p : pages) content.addView(p);
        app.addView(content, new LinearLayout.LayoutParams(-1, 0, 1));
        app.addView(buildTabs());
        root.addView(app);
        root.addView(buildFace());
        setContentView(root);
        show(0);
        phone.prepare();
        onState();
    }

    private void pickEngine() {
        if (talk != null) talk.stop();
        talk = prefs.engine() == Prefs.GEMINI && !prefs.geminiKey().isEmpty() ? byEar : byTurns;
    }

    // ---------------------------------------------------------------- conversation

    private View buildTalk() {
        LinearLayout page = ui.column();

        LinearLayout head = ui.row();
        head.setPaddingRelative(ui.dp(20), ui.dp(12), ui.dp(10), 0);
        head.addView(ui.title("پُل", 28));
        TextView ko = ui.text("다리", 15, Look.MUTED);
        ko.setPaddingRelative(ui.dp(8), ui.dp(8), 0, 0);
        head.addView(ko);
        head.addView(new View(this), ui.grow(1));
        head.addView(ui.iconButton(R.drawable.ic_book, Look.TEXT, 46, "جمله‌های آماده", this::showPhrases), ui.size(46, 46));
        head.addView(ui.iconButton(R.drawable.ic_face, Look.TEXT, 46, "حالت رو در رو", () -> face.setVisibility(View.VISIBLE)), ui.size(46, 46));
        head.addView(ui.iconButton(R.drawable.ic_trash, Look.TEXT, 46, "پاک کردن همهٔ گفتگو", this::askClear), ui.size(46, 46));
        page.addView(head);

        LinearLayout sub = ui.row();
        sub.setPaddingRelative(ui.dp(20), ui.dp(2), ui.dp(20), ui.dp(6));
        LinearLayout where = ui.row();
        where.setPaddingRelative(ui.dp(14), ui.dp(5), ui.dp(8), ui.dp(5));
        where.setBackground(Look.ripple(ui.round(0x14F4EFE6, 18, 0)));
        place = ui.strong("", 13, Look.TEXT);
        where.addView(place);
        where.addView(ui.icon(R.drawable.ic_down, Look.MUTED, 22), ui.size(20, 20));
        where.setOnClickListener(v -> choosePlace());
        sub.addView(where);
        page.addView(sub);
        markPlace();

        banner = ui.text("", 13, Look.WARN);
        banner.setPaddingRelative(ui.dp(20), 0, ui.dp(20), ui.dp(6));
        banner.setVisibility(View.GONE);
        banner.setOnClickListener(v -> show(2));
        page.addView(banner);

        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalFadingEdgeEnabled(true);
        scroll.setFadingEdgeLength(ui.dp(28));
        scroll.setVerticalScrollBarEnabled(false);
        list = ui.column();
        list.setPaddingRelative(ui.dp(16), 0, ui.dp(16), ui.dp(12));
        empty = ui.column();
        empty.setGravity(Gravity.CENTER);
        empty.addView(new Bridge(this), ui.size(-1, 210));
        TextView hello = ui.title("هر کدام به زبان خودتان حرف بزنید", 19);
        hello.setGravity(Gravity.CENTER);
        empty.addView(hello, ui.full(4));
        TextView how = ui.text("دکمهٔ وسط را بزنید. حرف هر نفر که تمام شد، ترجمه‌اش خوانده می‌شود.", 14, Look.MUTED);
        how.setGravity(Gravity.CENTER);
        how.setPaddingRelative(ui.dp(24), ui.dp(4), ui.dp(24), ui.dp(16));
        empty.addView(how);
        list.addView(empty, new LinearLayout.LayoutParams(-1, 0, 1));
        live = ui.column();
        live.setPaddingRelative(ui.dp(16), ui.dp(10), ui.dp(16), ui.dp(10));
        liveText = ui.text("", 17, Look.TEXT);
        live.addView(liveText);
        live.setVisibility(View.GONE);
        list.addView(live, ui.full(10));
        scroll.addView(list);
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout line = ui.row();
        line.setGravity(Gravity.CENTER);
        status = ui.strong("", 14, Look.MUTED);
        line.addView(status);
        turnChip = ui.strong("تعویض نوبت", 13, Look.TEXT);
        turnChip.setPaddingRelative(ui.dp(12), ui.dp(4), ui.dp(12), ui.dp(4));
        turnChip.setBackground(Look.ripple(ui.round(0x1FF4EFE6, 14, 0)));
        turnChip.setOnClickListener(v -> talk.flip());
        LinearLayout.LayoutParams tp = ui.size(-2, -2);
        tp.setMarginStart(ui.dp(10));
        line.addView(turnChip, tp);
        page.addView(line, ui.full(4));

        LinearLayout dock = ui.row();
        dock.setGravity(Gravity.CENTER);
        faName = ui.strong("فارسی", 14, Look.FA);
        koName = ui.strong("한국어", 14, Look.KO);
        faButton = side(faName, Look.FA, "یک جملهٔ فارسی", Conversation.FROM_FA);
        koButton = side(koName, Look.KO, "یک جملهٔ کره‌ای", Conversation.FROM_KO);
        orb = new Orb(this);
        orb.setContentDescription("شروع یا توقف گفتگوی خودکار");
        orb.setOnClickListener(v -> tap(Conversation.AUTO));
        dock.addView(faButton, ui.grow(-2));
        dock.addView(orb, ui.size(156, 148));
        dock.addView(koButton, ui.grow(-2));
        page.addView(dock);
        return page;
    }

    private View side(TextView name, int color, String label, int mode) {
        LinearLayout box = ui.column();
        box.setGravity(Gravity.CENTER);
        ImageView mic = ui.icon(R.drawable.ic_mic, color, 58);
        mic.setBackground(Look.ripple(ui.round(color & 0x24FFFFFF, 29, color & 0x66FFFFFF)));
        box.addView(mic, ui.size(58, 58));
        name.setGravity(Gravity.CENTER);
        name.setPaddingRelative(0, ui.dp(6), 0, 0);
        box.addView(name);
        box.setContentDescription(label);
        box.setTag(mic);
        mic.setOnClickListener(v -> tap(mode));
        box.setOnClickListener(v -> tap(mode));
        return box;
    }

    private View buildTabs() {
        LinearLayout bar = ui.row();
        bar.setPaddingRelative(ui.dp(24), ui.dp(4), ui.dp(24), ui.dp(8));
        String[] names = {"گفتگو", "نوشتاری", "تنظیمات"};
        int[] icons = {R.drawable.ic_chat, R.drawable.ic_keyboard, R.drawable.ic_tune};
        for (int i = 0; i < 3; i++) {
            final int page = i;
            LinearLayout t = ui.row();
            t.setGravity(Gravity.CENTER);
            tabIcons[i] = ui.icon(icons[i], Look.MUTED, 22);
            t.addView(tabIcons[i], ui.size(22, 22));
            tabNames[i] = ui.strong(names[i], 13, Look.TEXT);
            tabNames[i].setPaddingRelative(ui.dp(8), 0, 0, 0);
            t.addView(tabNames[i]);
            t.setOnClickListener(v -> show(page));
            t.setContentDescription(names[i]);
            tabs[i] = t;
            LinearLayout.LayoutParams p = ui.grow(44);
            p.setMargins(ui.dp(4), 0, ui.dp(4), 0);
            bar.addView(t, p);
        }
        return bar;
    }

    private void show(int page) {
        if (page != 0) talk.stop();
        for (int i = 0; i < 3; i++) {
            boolean on = i == page;
            pages[i].setVisibility(on ? View.VISIBLE : View.GONE);
            tabNames[i].setTextColor(on ? Look.TEXT : Look.MUTED);
            tabIcons[i].setImageTintList(android.content.res.ColorStateList.valueOf(on ? Look.TEXT : Look.MUTED));
            tabs[i].setBackground(Look.ripple(ui.round(on ? 0x1FF4EFE6 : 0, 22, 0)));
        }
    }

    /** Phone on the table between two people: the upper half faces the Korean speaker. */
    private View buildFace() {
        face = ui.column();
        face.setBackgroundColor(Look.INK);
        face.setVisibility(View.GONE);
        face.setClickable(true);
        faceTop = ui.strong("말씀하세요", 30, Look.TEXT);
        faceBottom = ui.strong("بفرمایید", 30, Look.TEXT);
        faceKo = faceButton(Look.KO, Conversation.FROM_KO);
        faceFa = faceButton(Look.FA, Conversation.FROM_FA);
        LinearLayout upper = half(faceTop, faceKo, Look.KO_BG);
        upper.setRotation(180);
        face.addView(upper, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout middle = ui.row();
        middle.setGravity(Gravity.CENTER);
        faceAuto = ui.title("", 15);
        faceAuto.setGravity(Gravity.CENTER);
        faceAuto.setTextColor(Look.INK);
        faceAuto.setBackground(ui.primary("", () -> { }).getBackground());
        faceAuto.setOnClickListener(v -> tap(Conversation.AUTO));
        middle.addView(faceAuto, ui.size(190, 46));
        middle.addView(ui.iconButton(R.drawable.ic_close, Look.TEXT, 46, "بستن", () -> face.setVisibility(View.GONE)), ui.size(46, 46));
        middle.setPaddingRelative(0, ui.dp(8), 0, ui.dp(8));
        face.addView(middle);
        face.addView(half(faceBottom, faceFa, Look.FA_BG), new LinearLayout.LayoutParams(-1, 0, 1));
        return face;
    }

    private TextView faceButton(int color, int mode) {
        TextView t = ui.title("", 17);
        t.setTextColor(Look.INK);
        t.setGravity(Gravity.CENTER);
        t.setBackground(Look.ripple(ui.round(color, 28, 0)));
        t.setOnClickListener(v -> tap(mode));
        return t;
    }

    private LinearLayout half(TextView words, TextView mic, int color) {
        LinearLayout h = ui.column();
        h.setPaddingRelative(ui.dp(22), ui.dp(16), ui.dp(22), ui.dp(18));
        h.setBackground(ui.round(color, 32, 0));
        words.setGravity(Gravity.CENTER);
        ScrollView s = new ScrollView(this);
        s.setFillViewport(true);
        s.addView(words);
        h.addView(s, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout.LayoutParams p = ui.size(-1, 56);
        p.topMargin = ui.dp(10);
        h.addView(mic, p);
        return h;
    }

    // ---------------------------------------------------------------- typed translation

    private View buildType() {
        ScrollView s = new ScrollView(this);
        LinearLayout page = ui.column();
        page.setPaddingRelative(ui.dp(20), ui.dp(14), ui.dp(20), ui.dp(20));
        page.addView(ui.title("ترجمهٔ نوشتاری", 24));
        EditText in = ui.field("متن فارسی یا کره‌ای را بنویسید یا بچسبانید…", "");
        in.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        in.setMinLines(5);
        in.setTextSize(18);
        in.setGravity(Gravity.TOP);
        in.setBackground(ui.round(Look.RAISED, 24, Look.LINE));
        page.addView(in, ui.full(12));

        LinearLayout result = ui.column();
        result.setPaddingRelative(ui.dp(18), ui.dp(14), ui.dp(18), ui.dp(8));
        result.setVisibility(View.GONE);
        TextView out = ui.text("", 22, Look.TEXT);
        out.setTextIsSelectable(true);
        TextView en = ui.text("", 14, Look.MUTED);
        en.setTextDirection(View.TEXT_DIRECTION_LTR);
        result.addView(out);
        result.addView(en, ui.full(6));
        final boolean[] toKorean = {true};
        LinearLayout actions = ui.row();
        actions.addView(ui.iconButton(R.drawable.ic_volume, Look.MUTED, 42, "پخش", () -> {
            if (!talk.replay(out.getText().toString(), toKorean[0])) toast("صدای این زبان روی گوشی نصب نیست");
        }), ui.size(42, 42));
        actions.addView(ui.iconButton(R.drawable.ic_copy, Look.MUTED, 42, "کپی", () -> copy(out.getText().toString())), ui.size(42, 42));
        result.addView(actions);

        TextView go = ui.primary("ترجمه کن", () -> {
            String t = in.getText().toString().trim();
            if (t.isEmpty() || needKey()) return;
            Boolean p = Script.isPersian(t);
            boolean persian = p == null || p;
            toKorean[0] = persian;
            result.setBackground(ui.bubble(persian));
            result.setVisibility(View.VISIBLE);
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
                        public void onTranslation(int st, String translation) {
                            out.setText(st == Reply.OK || st == Reply.ROUGH ? translation : "معنی متن روشن نبود؛ لطفاً کامل‌تر بنویسید.");
                        }

                        @Override
                        public void onDetails(String english, String corrected) {
                            String words = persian ? "" : Lexicon.in(t);
                            en.setText((prefs.showEnglish() ? english : "") + (words.isEmpty() ? "" : "\n" + words));
                        }

                        @Override
                        public void onError(String m) {
                            out.setText(m);
                        }
                    });
        });
        LinearLayout.LayoutParams gp = ui.size(-1, 54);
        gp.topMargin = ui.dp(14);
        page.addView(go, gp);
        page.addView(result, ui.full(16));
        s.addView(page);
        return s;
    }

    // ---------------------------------------------------------------- settings

    private View buildSettings() {
        ScrollView s = new ScrollView(this);
        s.setVerticalScrollBarEnabled(false);
        LinearLayout page = ui.column();
        page.setPaddingRelative(ui.dp(20), ui.dp(14), ui.dp(20), ui.dp(24));
        page.addView(ui.title("تنظیمات", 24));

        LinearLayout engine = section(page, "موتور ترجمه");
        TextView about = ui.text("", 13, Look.MUTED);
        LinearLayout google = ui.column(), free = ui.column(), paid = ui.column();
        String[] what = {
                "کلید نمی‌خواهد. گوشی هر بار فقط به یک زبان گوش می‌دهد؛ برای جمله‌های کوتاه مناسب است.",
                "هر دو زبان را هم‌زمان می‌شنود و حرف‌های طولانی را کامل ترجمه می‌کند. کلیدش رایگان است.",
                "دقت بالا در متن؛ شنیدن با گوشی است. از اعتبار پولی حساب API شما کم می‌شود."};
        Runnable refresh = () -> {
            int e = prefs.engine();
            about.setText(what[e]);
            free.setVisibility(e == Prefs.FREE ? View.VISIBLE : View.GONE);
            google.setVisibility(e == Prefs.GEMINI ? View.VISIBLE : View.GONE);
            paid.setVisibility(e == Prefs.CLAUDE ? View.VISIBLE : View.GONE);
        };
        engine.addView(choices(new String[]{"بدون کلید", "Gemini رایگان", "Claude"}, prefs.engine(), i -> {
            prefs.setEngine(i);
            pickEngine();
            refresh.run();
            onState();
        }), ui.full(10));
        engine.addView(about, ui.full(8));
        EditText gkey = secret("کلید Gemini", prefs.geminiKey());
        google.addView(gkey);
        TextView get = link("گرفتن کلید رایگان، قدم به قدم", this::activate);
        google.addView(get, ui.full(6));
        EditText email = ui.field("ایمیل شما (اختیاری)", prefs.email());
        email.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        free.addView(email);
        free.addView(ui.text("با نوشتن ایمیل، سهمیهٔ روزانه از ۵ هزار به ۵۰ هزار نویسه می‌رسد.", 12, Look.MUTED), ui.full(4));
        EditText ckey = secret("کلید Claude API", prefs.claudeKey());
        paid.addView(ckey);
        paid.addView(choices(new String[]{"Haiku", "Sonnet", "Opus"}, prefs.quality(), prefs::setQuality), ui.full(10));
        engine.addView(google, ui.full(10));
        engine.addView(free, ui.full(10));
        engine.addView(paid, ui.full(10));
        refresh.run();

        LinearLayout words = section(page, "نام‌ها و اصطلاحات شما");
        EditText terms = ui.field("مثلاً: عدنان = 아드난، ماخ = 마하", prefs.glossary());
        words.addView(terms, ui.full(10));
        LinearLayout.LayoutParams sp = ui.size(-1, 50);
        sp.topMargin = ui.dp(14);
        words.addView(ui.primary("ذخیره", () -> {
            prefs.setGeminiKey(gkey.getText().toString());
            prefs.setClaudeKey(ckey.getText().toString());
            prefs.setEmail(email.getText().toString());
            prefs.setGlossary(terms.getText().toString());
            pickEngine();
            toast("ذخیره شد");
            show(0);
            onState();
        }), sp);

        LinearLayout behave = section(page, "گفتگو");
        behave.addView(ui.text("صبر بعد از سکوت گوینده", 15, Look.TEXT), ui.full(10));
        behave.addView(choices(new String[]{"کوتاه", "متوسط", "بلند"}, prefs.pauseMs() == 800 ? 0 : prefs.pauseMs() == 1200 ? 1 : 2,
                i -> prefs.setPauseMs(new int[]{800, 1200, 2200}[i])), ui.full(6));
        behave.addView(toggle("خواندن ترجمه با صدا", prefs.autoSpeak(), prefs::setAutoSpeak), ui.full(10));
        behave.addView(toggle("نمایش انگلیسی برای کنترل", prefs.showEnglish(), prefs::setShowEnglish), ui.full(4));
        behave.addView(ui.text("همهٔ ترجمه‌ها رسمی و با بالاترین سطح احترام هستند (하십시오체).", 12, Look.MUTED), ui.full(8));

        LinearLayout help = section(page, "بررسی و کمک");
        TextView report = ui.text("", 13, Look.MUTED);
        help.addView(link("بررسی ترجمه، شنیدن و صدا", () -> {
            prefs.setGeminiKey(gkey.getText().toString());
            prefs.setClaudeKey(ckey.getText().toString());
            check(report);
        }), ui.full(8));
        help.addView(report);
        help.addView(link("نصب صدای زبان‌ها روی گوشی", () -> {
            for (String action : new String[]{"com.android.settings.TTS_SETTINGS", android.provider.Settings.ACTION_SETTINGS}) {
                try {
                    startActivity(new Intent(action));
                    return;
                } catch (Exception ignored) {
                    // this phone has no such page: open the general settings
                }
            }
        }), ui.full(4));
        help.addView(ui.text("حریم خصوصی: در حالت Gemini صدای گفتگو به گوگل فرستاده می‌شود و در طرح رایگان ممکن است برای بهبود "
                + "محصولات گوگل استفاده شود. در حالت بدون کلید، متن به سرویس MyMemory می‌رود و بدون اینترنت از Google Translate "
                + "روی گوشی استفاده می‌شود. حرف‌های محرمانه را با حالت‌های رایگان ترجمه نکنید.", 12, Look.MUTED), ui.full(10));
        s.addView(page);
        return s;
    }

    private LinearLayout section(LinearLayout page, String name) {
        LinearLayout box = ui.column();
        box.setPaddingRelative(ui.dp(18), ui.dp(14), ui.dp(18), ui.dp(18));
        box.setBackground(ui.round(Look.RAISED, 24, Look.LINE));
        box.addView(ui.title(name, 16));
        page.addView(box, ui.full(14));
        return box;
    }

    private EditText secret(String hint, String value) {
        EditText e = ui.field(hint, value);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        e.setTypeface(Typeface.DEFAULT);
        return e;
    }

    private TextView link(String s, Runnable tap) {
        TextView t = ui.strong(s, 15, Look.FA);
        t.setPaddingRelative(0, ui.dp(9), 0, ui.dp(9));
        t.setOnClickListener(v -> tap.run());
        return t;
    }

    private interface Picked {
        void on(int i);
    }

    private interface Switched {
        void on(boolean v);
    }

    private View choices(String[] names, int selected, Picked p) {
        LinearLayout bar = ui.row();
        int pad = ui.dp(4);
        bar.setPaddingRelative(pad, pad, pad, pad);
        bar.setBackground(ui.round(Look.INK, 18, 0));
        TextView[] all = new TextView[names.length];
        Picked mark = k -> {
            for (int i = 0; i < all.length; i++) {
                all[i].setBackground(Look.ripple(ui.round(i == k ? Look.TEXT : 0, 14, 0)));
                all[i].setTextColor(i == k ? Look.INK : Look.MUTED);
            }
        };
        for (int i = 0; i < names.length; i++) {
            final int k = i;
            all[i] = ui.strong(names[i], 14, Look.MUTED);
            all[i].setGravity(Gravity.CENTER);
            all[i].setSingleLine();
            all[i].setOnClickListener(v -> {
                mark.on(k);
                p.on(k);
            });
            bar.addView(all[i], ui.grow(42));
        }
        mark.on(selected);
        return bar;
    }

    private View toggle(String name, boolean initial, Switched t) {
        LinearLayout r = ui.row();
        r.addView(ui.text(name, 15, Look.TEXT), ui.grow(-2));
        android.widget.Switch sw = new android.widget.Switch(this);
        sw.setChecked(initial);
        sw.setContentDescription(name);
        sw.setOnCheckedChangeListener((b, on) -> t.on(on));
        r.addView(sw);
        r.setMinimumHeight(ui.dp(44));
        r.setOnClickListener(v -> sw.toggle());
        return r;
    }

    private void check(TextView report) {
        String state = "شنیدن: " + (talk == byEar ? "✓ Gemini، هر دو زبان با هم" : ears.describe())
                + "\nصدای کره‌ای: " + (voice.has(true) ? "✓" : "✗ نصب نیست")
                + "\nصدای فارسی: " + (voice.has(false) ? "✓" : "✗ نصب نیست؛ ترجمهٔ فارسی فقط نوشته می‌شود");
        report.setText(state + "\nترجمه: …");
        long t0 = SystemClock.elapsedRealtime();
        String say = "جلسهٔ فردا ساعت ده است";
        translator.translate(true, say, prefs.system(true), Prompts.user(Collections.emptyList(), say, "", true), new Answer() {
            @Override
            public void onTranslation(int st, String translation) {
                report.setText(state + "\nترجمه: ✓ " + translation + "  (" + (SystemClock.elapsedRealtime() - t0) / 100 / 10.0 + " ثانیه)");
            }

            @Override
            public void onError(String m) {
                report.setText(state + "\nترجمه: ✗ " + m);
            }
        });
    }

    // ---------------------------------------------------------------- sheets

    private interface Fill {
        void into(LinearLayout box, Dialog d);
    }

    private void sheet(String title, Fill f) {
        Dialog d = new Dialog(this, R.style.Sheet);
        LinearLayout box = ui.column();
        box.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        box.setPaddingRelative(ui.dp(22), ui.dp(12), ui.dp(22), ui.dp(26));
        box.setBackground(ui.round(Look.RAISED, 30, Look.LINE));
        View grip = new View(this);
        grip.setBackground(ui.round(0x33F4EFE6, 2, 0));
        LinearLayout.LayoutParams gp = ui.size(40, 4);
        gp.gravity = Gravity.CENTER;
        gp.bottomMargin = ui.dp(12);
        box.addView(grip, gp);
        box.addView(ui.title(title, 20));
        f.into(box, d);
        ScrollView s = new ScrollView(this);
        s.addView(box);
        d.setContentView(s);
        Window w = d.getWindow();
        w.setGravity(Gravity.BOTTOM);
        w.setLayout(-1, -2);
        d.show();
    }

    private void choosePlace() {
        sheet("کجا گفتگو می‌کنید؟", (box, d) -> {
            box.addView(ui.text("اصطلاحات و جمله‌های آمادهٔ همان جا به کار می‌رود.", 13, Look.MUTED));
            for (int i = 0; i < Scenarios.ALL.length; i++) {
                final int k = i;
                String[] n = Scenarios.ALL[i].name.split("  ");
                LinearLayout r = ui.row();
                r.setPaddingRelative(ui.dp(14), 0, ui.dp(14), 0);
                boolean on = k == prefs.scenario();
                r.setBackground(Look.ripple(ui.round(on ? 0x1FF4EFE6 : 0, 16, 0)));
                r.addView(ui.strong(n[0], 16, Look.TEXT));
                TextView ko = ui.text(n[1], 13, Look.MUTED);
                ko.setPaddingRelative(ui.dp(10), 0, 0, 0);
                r.addView(ko, ui.grow(-2));
                if (on) r.addView(ui.icon(R.drawable.ic_check, Look.FA, 22), ui.size(22, 22));
                r.setOnClickListener(v -> {
                    prefs.setScenario(k);
                    markPlace();
                    d.dismiss();
                });
                LinearLayout.LayoutParams p = ui.size(-1, 50);
                p.topMargin = ui.dp(k == 0 ? 10 : 2);
                box.addView(r, p);
            }
        });
    }

    private void markPlace() {
        place.setText(Scenarios.ALL[prefs.scenario()].name.split("  ")[0]);
    }

    /** Checked, ready phrases for the chosen situation: shown and read aloud in Korean. */
    private void showPhrases() {
        Scenarios.Scenario sc = prefs.current();
        sheet("جمله‌های آماده: " + sc.name.split("  ")[0], (box, d) -> {
            for (String[] p : sc.phrases) {
                LinearLayout r = ui.column();
                r.setPaddingRelative(ui.dp(14), ui.dp(9), ui.dp(14), ui.dp(9));
                r.setBackground(Look.ripple(ui.round(Look.FA_BG, 18, 0)));
                r.addView(ui.text(p[0], 14, Look.MUTED));
                r.addView(ui.strong(Look.words(p[1]), 17, Look.TEXT));
                r.setOnClickListener(v -> {
                    d.dismiss();
                    talk.stop();
                    Conversation.Turn t = new Conversation.Turn(true);
                    t.source = p[0];
                    t.translation = p[1];
                    t.ready = true;
                    onTurn(t);
                    if (prefs.autoSpeak() && !talk.replay(t.translation, true)) toast("صدای کره‌ای روی گوشی نصب نیست؛ متن را نشان دهید");
                });
                box.addView(r, ui.full(8));
            }
        });
    }

    private void askClear() {
        sheet("همهٔ گفتگو پاک شود؟", (box, d) -> {
            LinearLayout r = ui.row();
            TextView yes = ui.title("پاک کن", 16), no = ui.title("نه، بماند", 16);
            for (TextView t : new TextView[]{yes, no}) t.setGravity(Gravity.CENTER);
            yes.setTextColor(Look.INK);
            yes.setBackground(Look.ripple(ui.round(Look.WARN, 24, 0)));
            no.setBackground(Look.ripple(ui.round(0x1FF4EFE6, 24, 0)));
            yes.setOnClickListener(v -> {
                d.dismiss();
                clearAll();
            });
            no.setOnClickListener(v -> d.dismiss());
            r.addView(yes, ui.grow(50));
            LinearLayout.LayoutParams p = ui.grow(50);
            p.setMarginStart(ui.dp(10));
            r.addView(no, p);
            box.addView(r, ui.full(16));
        });
    }

    /** Removes every card, and what was said so far from the context for the next translations. */
    private void clearAll() {
        byTurns.forget();
        byEar.forget();
        while (list.getChildCount() > 2) list.removeViewAt(1);
        empty.setVisibility(View.VISIBLE);
        faceTop.setText("말씀하세요");
        faceBottom.setText("بفرمایید");
        banner.setVisibility(View.GONE);
    }

    /** Getting the free key, which lets the app hear both languages at once. */
    private void activate() {
        sheet("گفتگوی خودکار دقیق", (box, d) -> {
            box.addView(ui.text("گوشی به تنهایی هر لحظه فقط به یک زبان گوش می‌دهد و در گفتگوی خودکار اشتباه می‌کند. با کلید رایگان "
                    + "Gemini، اپ هر دو زبان را هم‌زمان می‌شنود و حرف‌های طولانی را هم کامل ترجمه می‌کند. کارت بانکی لازم نیست.", 14, Look.MUTED), ui.full(4));
            boolean have = !prefs.geminiKey().isEmpty();
            LinearLayout.LayoutParams p = ui.size(-1, 54);
            p.topMargin = ui.dp(16);
            if (have) {
                box.addView(ui.primary("با کلیدی که روی گوشی دارم فعال کن", () -> useKey(d, prefs.geminiKey())), p);
            } else {
                box.addView(ui.primary("۱. باز کردن صفحهٔ کلید", () -> {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(KEY_PAGE)));
                    } catch (Exception e) {
                        toast(KEY_PAGE);
                    }
                }), p);
                box.addView(ui.text("در آن صفحه Create API key را بزنید و کلید را کپی کنید.", 13, Look.MUTED), ui.full(8));
                TextView paste = ui.title("۲. چسباندن کلید کپی‌شده", 16);
                paste.setGravity(Gravity.CENTER);
                paste.setBackground(Look.ripple(ui.round(0x1FF4EFE6, 26, 0)));
                paste.setOnClickListener(v -> {
                    ClipboardManager c = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    ClipData clip = c == null ? null : c.getPrimaryClip();
                    CharSequence t = clip == null || clip.getItemCount() == 0 ? null : clip.getItemAt(0).coerceToText(this);
                    String k = t == null ? "" : t.toString().trim();
                    if (k.length() < 25 || k.length() > 200 || k.matches("(?s).*\\s.*")) toast("کلیدی کپی نشده است؛ اول قدم ۱ را انجام دهید");
                    else useKey(d, k);
                });
                box.addView(paste, p);
            }
            TextView skip = ui.strong("فعلاً بدون کلید، نوبتی گفتگو می‌کنیم", 14, Look.MUTED);
            skip.setGravity(Gravity.CENTER);
            skip.setPaddingRelative(0, ui.dp(16), 0, 0);
            skip.setOnClickListener(v -> {
                d.dismiss();
                prefs.setTurnsAccepted();
                tap(Conversation.AUTO);
            });
            box.addView(skip);
        });
    }

    private void useKey(Dialog d, String key) {
        d.dismiss();
        prefs.setGeminiKey(key);
        prefs.setEngine(Prefs.GEMINI);
        recreate();
        Toast.makeText(getApplicationContext(), "فعال شد؛ دکمهٔ وسط را بزنید و حرف بزنید", Toast.LENGTH_LONG).show();
    }

    // ---------------------------------------------------------------- actions

    private boolean needKey() {
        if (prefs.engine() == Prefs.FREE || prefs.engine() == Prefs.CLAUDE && !prefs.claudeKey().isEmpty()
                || prefs.engine() == Prefs.GEMINI && !prefs.geminiKey().isEmpty()) return false;
        face.setVisibility(View.GONE);
        if (prefs.engine() == Prefs.GEMINI) {
            activate();
        } else {
            show(2);
            toast("کلید Claude را وارد کنید یا موتور دیگری انتخاب کنید");
        }
        return true;
    }

    private void tap(int mode) {
        orb.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        if (needKey()) return;
        if (mode == Conversation.AUTO && talk == byTurns && !talk.running() && !prefs.turnsAccepted()) {
            activate();
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingMode = mode;
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
            return;
        }
        if (talk.running() && talk.mode() == mode) {
            if (mode == Conversation.AUTO) talk.stop();
            else talk.finish();
        } else {
            if (prefs.engine() == Prefs.CLAUDE) claude.warmUp();
            if (prefs.engine() == Prefs.GEMINI) gemini.warmUp();
            talk.start(mode);
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        if (code != REQ_MIC) return;
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED && pendingMode >= 0) tap(pendingMode);
        else toast("بدون اجازهٔ میکروفون، ترجمهٔ صوتی ممکن نیست");
        pendingMode = -1;
    }

    // ---------------------------------------------------------------- what the conversation reports

    @Override
    public void onState() {
        if (status == null || faceAuto == null) return;
        boolean on = talk.running(), both = talk == byEar, fa = talk.expectPersian();
        int m = talk.mode();
        boolean auto = on && m == Conversation.AUTO;
        String s;
        int o;
        if (talk.speaking()) {
            s = "در حال خواندن ترجمه";
            o = Orb.SPEAKING;
        } else if (talk.translating() && !byEar.hearing()) {
            s = "در حال ترجمه…";
            o = Orb.WORKING;
        } else if (on) {
            s = byEar.hearing() ? "می‌شنوم…" : auto && both ? "گوش می‌دهم  ·  듣고 있습니다" : fa ? "گوش می‌دهم: فارسی" : "듣고 있습니다: 한국어";
            o = Orb.LISTENING;
        } else {
            s = "برای گفتگو بزنید";
            o = Orb.IDLE;
        }
        status.setText(s);
        orb.state(o);
        turnChip.setVisibility(auto && !both ? View.VISIBLE : View.GONE);
        side(faButton, faName, Look.FA, on && m == Conversation.FROM_FA, "فارسی", "تمام شد");
        side(koButton, koName, Look.KO, on && m == Conversation.FROM_KO, "한국어", "끝");
        if (!on) glow.set(0.45f, 0.45f);
        else if (auto && both) glow.set(0.85f, 0.85f);
        else glow.set(fa ? 1f : 0.2f, fa ? 0.2f : 1f);
        faceKo.setText(on && m == Conversation.FROM_KO ? "끝" : auto && (both || !fa) && !talk.speaking() ? "듣고 있습니다" : "한국어로 말하기");
        faceFa.setText(on && m == Conversation.FROM_FA ? "تمام شد" : auto && (both || fa) && !talk.speaking() ? "گوش می‌دهم" : "فارسی صحبت می‌کنم");
        faceAuto.setText(auto ? "توقف  ·  정지" : "خودکار  ·  자동");
        if (!on) live.setVisibility(View.GONE);
        if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void side(View box, TextView name, int color, boolean on, String idle, String done) {
        ImageView mic = (ImageView) box.getTag();
        mic.setBackground(Look.ripple(ui.round(on ? color : color & 0x24FFFFFF, 29, color & 0x66FFFFFF)));
        mic.setImageTintList(android.content.res.ColorStateList.valueOf(on ? Look.INK : color));
        name.setText(on ? done : idle);
    }

    @Override
    public void onPartial(boolean persian, String text) {
        empty.setVisibility(View.GONE);
        live.setBackground(ui.bubble(persian));
        liveText.setText(text);
        live.setVisibility(View.VISIBLE);
        (persian ? faceBottom : faceTop).setText(text);
        scrollDown();
    }

    private static final class Card {
        View root;
        TextView src, dst, en, words;
    }

    @Override
    public void onTurn(Conversation.Turn t) {
        empty.setVisibility(View.GONE);
        live.setVisibility(View.GONE);
        Card k = new Card();
        LinearLayout card = ui.column();
        card.setPaddingRelative(ui.dp(18), ui.dp(14), ui.dp(18), ui.dp(6));
        card.setBackground(ui.bubble(t.persian));
        k.root = card;
        k.src = ui.text("", 14, Look.MUTED);
        k.dst = ui.strong("", 21, Look.TEXT);
        k.en = ui.text("", 13, Look.MUTED);
        k.en.setTextDirection(View.TEXT_DIRECTION_LTR);
        k.words = ui.text("", 13, Look.KO);
        card.addView(k.src);
        card.addView(k.dst, ui.full(3));
        card.addView(k.en, ui.full(4));
        card.addView(k.words, ui.full(4));
        LinearLayout actions = ui.row();
        actions.addView(ui.iconButton(R.drawable.ic_volume, Look.MUTED, 40, "پخش", () -> {
            if (!talk.replay(t.translation, t.persian)) toast("صدای این زبان روی گوشی نصب نیست");
        }), ui.size(40, 40));
        actions.addView(ui.iconButton(R.drawable.ic_copy, Look.MUTED, 40, "کپی", () -> copy(t.translation)), ui.size(40, 40));
        actions.addView(ui.iconButton(R.drawable.ic_expand, Look.MUTED, 40, "نمایش بزرگ", () -> enlarge(t)), ui.size(40, 40));
        actions.addView(ui.iconButton(R.drawable.ic_open, Look.MUTED, 40, "باز کردن در Google Translate", () -> openGoogle(t.shownSource())), ui.size(40, 40));
        LinearLayout.LayoutParams ap = ui.size(-2, -2);
        ap.setMarginStart(ui.dp(-9));
        card.addView(actions, ap);
        t.view = k;
        LinearLayout.LayoutParams p = ui.full(10);
        if (t.persian) p.setMarginEnd(ui.dp(34));
        else p.setMarginStart(ui.dp(34));
        list.addView(card, list.indexOfChild(live), p);
        card.setAlpha(0);
        card.setTranslationY(ui.dp(18));
        card.animate().alpha(1).translationY(0).setDuration(220).start();
        if (list.getChildCount() > 42) list.removeViewAt(1);       // keep memory use flat
        onUpdate(t);
    }

    @Override
    public void onUpdate(Conversation.Turn t) {
        if (!(t.view instanceof Card)) return;
        Card k = (Card) t.view;
        live.setVisibility(View.GONE);
        k.src.setText(Look.words(t.shownSource()));
        boolean ok = t.ready && (t.status == Reply.OK || t.status == Reply.ROUGH);
        String shown = t.failed ? (t.translation.isEmpty() ? "" : t.translation + "\n") + t.error + "\nبرای تلاش دوباره اینجا بزنید"
                : t.ready && !ok ? "زبان یا جمله درست شنیده نشد؛ لطفاً دوباره بفرمایید.\n잘 들리지 않았습니다. 다시 말씀해 주십시오."
                : t.translation.isEmpty() ? "…" : t.translation;
        k.dst.setText(Look.words(shown));
        k.dst.setTextSize(t.failed || t.ready && !ok ? 15 : shown.length() > 220 ? 18 : 21);
        k.dst.setTextColor(t.failed ? Look.WARN : Look.TEXT);
        k.dst.setAlpha(ok || t.failed ? 1f : 0.7f);
        k.dst.setOnClickListener(t.failed ? x -> talk.retry(t) : null);
        k.dst.setClickable(t.failed);
        k.en.setText(prefs.showEnglish() || t.english.startsWith("⚠") ? t.english : "");
        k.en.setVisibility(k.en.length() > 0 ? View.VISIBLE : View.GONE);
        String words = ok && !t.persian ? Lexicon.in(t.shownSource()) : "";
        k.words.setText(words);
        k.words.setVisibility(words.isEmpty() ? View.GONE : View.VISIBLE);
        if (ok) {
            (t.persian ? faceTop : faceBottom).setText(Look.words(t.translation));
            (t.persian ? faceBottom : faceTop).setText(Look.words(t.shownSource()));
        } else if (t.ready) {
            faceTop.setText("다시 말씀해 주십시오.");
            faceBottom.setText("لطفاً دوباره بفرمایید.");
        }
        scrollDown();
    }

    @Override
    public void onRemove(Conversation.Turn t) {
        if (t.view instanceof Card) list.removeView(((Card) t.view).root);
    }

    @Override
    public void onMessage(String message) {
        status.setText(message);
        toast(message);
    }

    /** One translation over the whole screen, to show to the other person. */
    private void enlarge(Conversation.Turn t) {
        Dialog d = new Dialog(this, R.style.Sheet);
        TextView v = ui.title(Look.words(t.translation), t.translation.length() > 120 ? 26 : 38);
        v.setGravity(Gravity.CENTER);
        v.setPaddingRelative(ui.dp(28), ui.dp(40), ui.dp(28), ui.dp(40));
        ScrollView s = new ScrollView(this);
        s.setFillViewport(true);
        s.setBackgroundColor(t.persian ? Look.FA_BG : Look.KO_BG);
        s.addView(v);
        v.setOnClickListener(x -> d.dismiss());
        d.setContentView(s);
        d.getWindow().setLayout(-1, -1);
        d.show();
    }

    @Override
    protected void onPause() {
        super.onPause();
        talk.stop();
    }

    @Override
    protected void onDestroy() {
        byTurns.stop();
        byEar.stop();
        voice.close();
        phone.close();
        online.close();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (face.getVisibility() == View.VISIBLE) face.setVisibility(View.GONE);
        else if (pages[0].getVisibility() != View.VISIBLE) show(0);
        else super.onBackPressed();
    }

    private void scrollDown() {
        if (scrolling) return;                         // many updates a second while someone talks
        scrolling = true;
        scroll.postDelayed(() -> {
            scrolling = false;
            scroll.smoothScrollTo(0, Math.max(0, list.getHeight() - scroll.getHeight()));
        }, 60);
    }

    /** The Google Translate app with this sentence, for a second opinion. */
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
        if (c == null || TextUtils.isEmpty(s)) return;
        c.setPrimaryClip(ClipData.newPlainText("pol", s));
        toast("کپی شد");
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }
}
