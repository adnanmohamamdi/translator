package com.pol.translator;

import static org.junit.Assert.assertTrue;

import android.Manifest;
import android.app.Activity;
import android.app.Instrumentation;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** The whole app on a device: fake ears, a fake Claude server, the real screens and the real voice. */
@RunWith(AndroidJUnit4.class)
public class AppTest {
    private final Instrumentation ins = InstrumentationRegistry.getInstrumentation();
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private Activity app;
    private int sounds;

    @Test
    public void autoConversation() throws Exception {
        Context ctx = ins.getTargetContext();
        ins.getUiAutomation().grantRuntimePermission(ctx.getPackageName(), Manifest.permission.RECORD_AUDIO);
        ins.getUiAutomation().grantRuntimePermission(ins.getContext().getPackageName(), Manifest.permission.RECORD_AUDIO);
        PhoneEars.only = new ComponentName(ins.getContext().getPackageName(), FakeEarsService.class.getName());
        Claude.base = "http://127.0.0.1:" + serve();
        new Prefs(ctx).setClaudeKey("sk-ant-test");
        Gemini.base = Claude.base;
        new Prefs(ctx).setGeminiKey("test");
        new Prefs(ctx).setEngine(Prefs.GEMINI);

        Microphone.recording = recording();
        app = ins.startActivitySync(new Intent(ctx, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        SystemClock.sleep(2500);
        shot("1-start");
        press("شروع یا توقف گفتگوی خودکار");
        SystemClock.sleep(2000);
        shot("2-listening");
        waitFor("안녕하십니까. 좋은 하루 보내고 계십니까?", 20000);
        waitFor("سلام. از دیدارتان خوشوقتم.", 60000);
        waitFor("Hello. Nice to meet you.", 5000);
        shot("3-both");
        assertTrue("sound is sent", requests.toString().contains("inlineData"));
        press("حالت رو در رو");
        SystemClock.sleep(500);
        shot("4-face");
        press("بستن");
        press("شروع یا توقف گفتگوی خودکار");
        press("جمله‌های آماده");
        SystemClock.sleep(600);
        shot("5-phrases");
        ins.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
        ins.runOnMainSync(() -> {
            try {
                java.lang.reflect.Method m = MainActivity.class.getDeclaredMethod("clearAll");
                m.setAccessible(true);
                m.invoke(app);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        assertTrue("cards are gone", find(app.getWindow().getDecorView(), "Hello. Nice to meet you.") == null);
        press("نوشتاری");
        SystemClock.sleep(300);
        shot("6-typed");
        press("تنظیمات");
        SystemClock.sleep(500);
        shot("7-settings");
        ins.runOnMainSync(app::finish);
    }

    /** Without a key: real voices, the app's own language detection, and the real free translator. */
    @Test
    public void switchesBetweenLanguagesWithoutAKey() throws Exception {
        Context ctx = ins.getTargetContext();
        ins.getUiAutomation().grantRuntimePermission(ctx.getPackageName(), Manifest.permission.RECORD_AUDIO);
        ins.getUiAutomation().grantRuntimePermission(ins.getContext().getPackageName(), Manifest.permission.RECORD_AUDIO);
        PhoneEars.only = new ComponentName(ins.getContext().getPackageName(), FakeEarsService.class.getName());
        Prefs prefs = new Prefs(ctx);
        prefs.setEngine(Prefs.FREE);
        prefs.setNoRecordings(false);
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        o.write(new byte[48000]);
        for (String clip : new String[]{"v10.pcm", "v00.pcm", "v01.pcm", "v11.pcm"}) {       // fa, ko, ko, fa
            java.io.InputStream in = ins.getContext().getAssets().open(clip);
            byte[] b = new byte[200000];
            for (int n; (n = in.read(b)) > 0; ) o.write(b, 0, n);
            o.write(new byte[32000 * 14]);
        }
        Microphone.recording = o.toByteArray();
        app = ins.startActivitySync(new Intent(ctx, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        SystemClock.sleep(1500);
        press("شروع یا توقف گفتگوی خودکار");
        long end = SystemClock.elapsedRealtime() + 100000;
        int fa = 0, ko = 0;
        while (SystemClock.elapsedRealtime() < end && (fa < 2 || ko < 2)) {
            SystemClock.sleep(500);
            int[] n = new int[2];
            ins.runOnMainSync(() -> {
                n[0] = count(app.getWindow().getDecorView(), "میخوام ویزامو تمدید کنم چه مدارکی لازمه");
                n[1] = count(app.getWindow().getDecorView(), "외국인등록증하고 여권을 보여 주세요");
            });
            fa = n[0];
            ko = n[1];
        }
        SystemClock.sleep(3000);
        shot("8-switch");
        assertTrue("two Persian and two Korean sentences: " + fa + ", " + ko, fa == 2 && ko == 2);
        ins.runOnMainSync(app::finish);
    }

    /** The network gives the same answers in the app as where it was trained. */
    @Test
    public void languageDetection() throws Exception {
        LanguageId id = new LanguageId(ins.getTargetContext());
        id.load();
        for (String line : new String(all("vectors.txt"), StandardCharsets.UTF_8).trim().split("\n")) {
            String[] p = line.split(" ");
            long t0 = SystemClock.elapsedRealtime();
            float got = id.score(all(p[0]));
            android.util.Log.i("Pol", line + " got " + got + " in " + (SystemClock.elapsedRealtime() - t0) + " ms");
            org.junit.Assert.assertEquals(line, Float.parseFloat(p[1]), got, 0.6f);
        }
    }

    private byte[] all(String asset) throws Exception {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        try (java.io.InputStream in = ins.getContext().getAssets().open(asset)) {
            byte[] b = new byte[65536];
            for (int n; (n = in.read(b)) > 0; ) o.write(b, 0, n);
        }
        return o.toByteArray();
    }

    private int count(View v, String text) {
        int n = v instanceof TextView && ((TextView) v).getText().toString().replace("\u2060", "").equals(text) ? 1 : 0;
        if (v instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) n += count(((ViewGroup) v).getChildAt(i), text);
        return n;
    }

    /** Without a key: the phone's speech service, in turns, and the real free translator. */
    @Test
    public void conversationWithoutAKey() throws Exception {
        Context ctx = ins.getTargetContext();
        ins.getUiAutomation().grantRuntimePermission(ctx.getPackageName(), Manifest.permission.RECORD_AUDIO);
        ins.getUiAutomation().grantRuntimePermission(ins.getContext().getPackageName(), Manifest.permission.RECORD_AUDIO);
        PhoneEars.only = new ComponentName(ins.getContext().getPackageName(), FakeEarsService.class.getName());
        Prefs prefs = new Prefs(ctx);
        prefs.setEngine(Prefs.FREE);
        prefs.setGeminiKey("");
        prefs.setNoRecordings(true);
        app = ins.startActivitySync(new Intent(ctx, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        SystemClock.sleep(1500);
        press("شروع یا توقف گفتگوی خودکار");
        SystemClock.sleep(300);
        waitFor("안녕하십니까? 좋은 하루 되십시오.", 20000);
        waitFor("سلام، از دیدن شما خوشوقتم.", 40000);
        shot("9-turns");
        ins.runOnMainSync(app::finish);
    }

    /** Two voices with a pause between them, then silence. */
    private static byte[] recording() {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        int[] ms = {1500, 2500, 14000, 3000, 16000, 3000};       // again, if the phone was still speaking
        java.util.Random r = new java.util.Random(1);
        int n = 0;
        for (int k = 0; k < ms.length; k++) {
            for (int i = 0; i < ms[k] * 16; i++, n++) {
                double v = r.nextGaussian() * 40;
                if (k % 2 == 1) v += 6000 * (0.3 + 0.7 * Math.abs(Math.sin(n / 16000.0 * 12))) * Math.sin(n * 0.08);
                short s = (short) v;
                o.write(s);
                o.write(s >> 8);
            }
        }
        return o.toByteArray();
    }

    private View described(View v, String label) {
        if (v.getVisibility() != View.VISIBLE) return null;
        if (v.isClickable() && label.contentEquals(v.getContentDescription() == null ? "" : v.getContentDescription())) return v;
        if (v instanceof ViewGroup) {
            for (int i = ((ViewGroup) v).getChildCount() - 1; i >= 0; i--) {
                View f = described(((ViewGroup) v).getChildAt(i), label);
                if (f != null) return f;
            }
        }
        return null;
    }

    private void press(String label) {
        View v = described(app.getWindow().getDecorView(), label);
        assertTrue("on screen: " + label, v != null);
        ins.runOnMainSync(v::performClick);
        ins.waitForIdleSync();
    }

    /** The real online translator; its output is kept to be read by a person. */
    @Test
    public void onlineTranslator() throws Exception {
        String[][] say = {
                {"fa", "سلام خوبی"}, {"fa", "من فردا ساعت ده با استاد جلسه دارم"}, {"fa", "میشه لطفا این فرم رو امضا کنید"},
                {"fa", "آب گرم اتاقم قطع شده لطفا کسی رو بفرستید"}, {"fa", "من به این دارو حساسیت دارم"},
                {"fa", "میخوام ویزامو تمدید کنم چه مدارکی لازمه"}, {"fa", "نتایج شبیه سازی رو تا جمعه براتون میفرستم"},
                {"fa", "این غذا گوشت خوک داره"}, {"fa", "ببخشید دیر کردم اتوبوس تاخیر داشت"}, {"fa", "کارت اقامتم کی آماده میشه"}, {"fa", "استاد من نمیتونم جلسه فردا بیام چون باید برم بیمارستان میشه پنجشنبه بیام"},
                {"fa", "ما داریم یک حلگر جریان تراکم پذیر برای عدد ماخ پایین توسعه میدیم"}, {"ko", "다음 주 화요일에 연구실 회의가 있으니까 발표 자료를 준비해 주세요"},
                {"ko", "안녕하세요"}, {"ko", "내일 회의는 오후 세 시로 변경되었습니다"}, {"ko", "보고서를 금요일까지 제출해 주세요"},
                {"ko", "여권하고 외국인등록증을 보여 주세요"}, {"ko", "이 약은 하루 세 번 식후에 드세요"},
                {"ko", "기숙사비는 다음 주까지 내셔야 합니다"}, {"ko", "교수님은 지금 자리에 안 계세요"},
                {"ko", "논문은 잘 되어 가고 있어요"}, {"ko", "현금으로 하시겠어요 카드로 하시겠어요"},
        };
        String[][] hard = {
                {"fa", "با توجه به اینکه بودجه پروژه هنوز تایید نشده خواهشمندم خرید تجهیزات رو تا تصویب نهایی به تعویق بندازید"},
                {"fa", "اگر امکانش هست میخواستم زمان دفاع رو دو هفته عقب بندازیم چون نتایج آزمایشگاهی هنوز کامل نیست"},
                {"fa", "هرچند روش پیشنهادی دقت بالاتری داره اما هزینه محاسباتیش برای شبکه های بزرگ خیلی زیاده"},
                {"fa", "تو الان کجایی من ده دقیقه دیگه میرسم"},
                {"ko", "연구비 집행 기한이 이번 달 말까지이므로 미집행 잔액은 반납하셔야 하며 연장을 원하시면 사유서를 첨부하여 신청해 주시기 바랍니다"},
                {"ko", "제출하신 서류에 미비한 점이 있어서 보완 요청을 드렸는데 아직 회신을 받지 못했습니다"},
                {"ko", "수치해석 결과가 실험값과 차이가 나는 이유는 난류 모델의 한계 때문인 것으로 보입니다"},
                {"ko", "야 너 밥 먹었어 빨리 와"},
        };
        int more = say.length;
        say = java.util.Arrays.copyOf(say, more + hard.length);
        System.arraycopy(hard, 0, say, more, hard.length);
        say = java.util.Arrays.copyOf(say, say.length + 4);
        say[say.length - 4] = new String[]{"fa", "سلام استاد من دیروز نتایج شبیه سازی رو بررسی کردم دقت حلگر در عدد ماخ پایین خوب نیست برای همین روش جدیدی پیاده سازی کردم الان خطا نصف شده فقط زمان محاسبات کمی بیشتر شده میخواستم نظر شما رو بدونم اگر موافق باشید مقاله رو هفته آینده براتون میفرستم"};
        say[say.length - 3] = new String[]{"ko", "안녕하세요 이번 학기 연구비 정산 때문에 연락드렸습니다 구비서류가 아직 제출되지 않았습니다 견적서하고 세금계산서를 금요일까지 산학협력단에 보내 주세요 기한이 지나면 불이익이 있을 수 있으니까 꼭 확인해 주시기 바랍니다 궁금한 점이 있으면 언제든지 말씀해 주세요"};
        say[say.length - 2] = new String[]{"ko", "요즘 일이 많아서 너무 답답해요 설상가상으로 감기 몸살까지 왔어요 그래도 고진감래라고 하잖아요 조금만 더 힘내 봐요"};
        say[say.length - 1] = new String[]{"ko", "보증금은 퇴실 점검이 끝난 후에 환급해 드립니다 관리비를 납부하지 않으시면 보증금에서 공제합니다"};
        StringBuilder log = new StringBuilder();
        OnlineTranslator[] t = {null};
        Prefs prefs = new Prefs(ins.getTargetContext());
        ins.runOnMainSync(() -> t[0] = new OnlineTranslator(prefs, new PhoneTranslator(prefs), () -> true, m -> { }));
        for (String[] s : say) {
            java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
            log.append(s[1]).append('\n');
            long t0 = SystemClock.elapsedRealtime();
            ins.runOnMainSync(() -> t[0].translate(s[0].equals("fa"), s[1], "", "", new Conversation.Translator.Callback() {
                @Override public void onProgress(String x) { }
                @Override public void onTranslation(int status, String x) {
                    log.append("   → ").append(x).append("  [").append(SystemClock.elapsedRealtime() - t0).append(" ms]\n");
                }
                @Override public void onDetails(String en, String c) {
                    log.append("   = ").append(en).append('\n');
                    done.countDown();
                }
                @Override public void onError(String m) {
                    log.append("   ✗ ").append(m).append('\n');
                    done.countDown();
                }
            }));
            assertTrue(s[1], done.await(120, java.util.concurrent.TimeUnit.SECONDS));
        }
        try (FileOutputStream o = new FileOutputStream(new File(ins.getTargetContext().getExternalFilesDir(null), "translations.txt"))) {
            o.write(log.toString().getBytes(StandardCharsets.UTF_8));
        }
        // The free service has a daily limit per address, which the build machines share.
        assertTrue(log.toString(), !log.toString().contains("✗") || log.toString().contains("سهمیه"));
    }

    private int serve() throws Exception {
        ServerSocket server = new ServerSocket(0, 20, InetAddress.getByName("127.0.0.1"));
        Thread t = new Thread(() -> {
            while (true) {
                try {
                    Socket s = server.accept();
                    new Thread(() -> answer(s)).start();
                } catch (Exception e) {
                    return;
                }
            }
        });
        t.setDaemon(true);
        t.start();
        return server.getLocalPort();
    }

    private void answer(Socket s) {
        try (Socket c = s) {
            BufferedReader in = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.ISO_8859_1));
            String first = in.readLine(), line;
            int length = 0;
            while ((line = in.readLine()) != null && !line.isEmpty()) {
                if (line.toLowerCase().startsWith("content-length:")) length = Integer.parseInt(line.substring(15).trim());
            }
            char[] raw = new char[length];
            for (int n = 0; n < length; ) n += in.read(raw, n, length - n);
            String body = new String(new String(raw).getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8);
            OutputStream out = c.getOutputStream();
            if (first == null || !first.startsWith("POST")) {
                out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes());
                return;
            }
            requests.add(body);
            boolean sound = body.contains("inlineData");
            // the second recording is the Korean speaker
            boolean fa = sound ? sounds++ == 0 : body.contains("Utterance (Persian)");
            String[] parts = fa
                    ? new String[]{"<status>ok</status><t>안녕하십니까. ", "좋은 하루 보내고 계십니까?</t>", "<en>Hello. Are you having a good day?</en><src>سلام، وقت بخیر.</src>"}
                    : new String[]{"<status>ok</status><t>سلام. ", "از دیدارتان خوشوقتم.</t>", "<en>Hello. Nice to meet you.</en><src>네, 안녕하십니까. 반갑습니다.</src>"};
            out.write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n".getBytes());
            if (sound) {
                parts = fa ? new String[]{"<lang>fa</lang><src>سلام، وقت بخیر.</src>", "<t>안녕하십니까. 좋은 하루 ", "보내고 계십니까?</t><en>Hello. Are you having a good day?</en>"}
                        : new String[]{"<lang>ko</lang><src>네, 안녕하십니까. 반갑습니다.</src>", "<t>سلام. از دیدارتان ", "خوشوقتم.</t><en>Hello. Nice to meet you.</en>"};
            }
            boolean google = first.contains("streamGenerateContent");
            for (String p : parts) {
                Thread.sleep(150);
                if (google) {
                    out.write(("data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"" + p + "\"}]}}]}\r\n\r\n").getBytes(StandardCharsets.UTF_8));
                    out.flush();
                    continue;
                }
                out.write(("event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"text_delta\",\"text\":\""
                        + p + "\"}}\n\n").getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
            if (!google) out.write("event: message_stop\ndata: {\"type\":\"message_stop\"}\n\n".getBytes());
        } catch (Exception ignored) {
        }
    }

    private TextView find(View v, String text) {
        if (v.getVisibility() != View.VISIBLE) return null;
        if (v instanceof TextView && ((TextView) v).getText().toString().replace("\u2060", "").equals(text)) return (TextView) v;
        if (v instanceof ViewGroup) {
            for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) {
                TextView f = find(((ViewGroup) v).getChildAt(i), text);
                if (f != null) return f;
            }
        }
        return null;
    }

    private void waitFor(String text, long ms) throws Exception {
        long end = SystemClock.elapsedRealtime() + ms;
        while (SystemClock.elapsedRealtime() < end) {
            boolean[] seen = {false};
            ins.runOnMainSync(() -> seen[0] = find(app.getWindow().getDecorView(), text) != null);
            if (seen[0]) return;
            SystemClock.sleep(100);
        }
        shot("failed");
        throw new AssertionError("never appeared: " + text + "; requests: " + requests.size());
    }

    private void shot(String name) throws Exception {
        SystemClock.sleep(400);
        Bitmap b = ins.getUiAutomation().takeScreenshot();
        if (b == null) return;
        try (FileOutputStream o = new FileOutputStream(new File(ins.getTargetContext().getExternalFilesDir(null), name + ".png"))) {
            b.compress(Bitmap.CompressFormat.PNG, 100, o);
        }
    }
}
