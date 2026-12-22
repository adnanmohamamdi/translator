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

        app = ins.startActivitySync(new Intent(ctx, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        SystemClock.sleep(2500);
        shot("1-start");
        click("گفتگوی خودکار");
        waitFor("안녕하십니까. 좋은 하루 보내고 계십니까?", 15000);
        shot("2-persian");
        waitFor("سلام. از دیدارتان خوشوقتم.", 40000);
        waitFor("Hello. Nice to meet you.", 5000);
        shot("3-both");
        click("رو‌در‌رو");
        SystemClock.sleep(500);
        shot("4-face");
        click("بستن ✕");
        click("توقف");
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
        click("نوشتاری");
        shot("5-typed");
        click("تنظیمات");
        SystemClock.sleep(500);
        new Prefs(ctx).setEngine(Prefs.CLAUDE);
        click("🔍 بررسی ترجمه، تشخیص گفتار و صدای گوشی");
        SystemClock.sleep(2000);
        shot("6-settings");
        View check = find(app.getWindow().getDecorView(), "🔍 بررسی ترجمه، تشخیص گفتار و صدای گوشی");
        ins.runOnMainSync(() -> ((View) check.getParent().getParent()).scrollBy(0, 5000));
        SystemClock.sleep(500);
        shot("7-settings-end");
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
        StringBuilder log = new StringBuilder();
        OnlineTranslator[] t = {null};
        Prefs prefs = new Prefs(ins.getTargetContext());
        ins.runOnMainSync(() -> t[0] = new OnlineTranslator(prefs, new PhoneTranslator(prefs), m -> { }));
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
        assertTrue(log.toString(), !log.toString().contains("✗"));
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
            boolean fa = body.contains("Utterance (Persian)");
            String[] parts = fa
                    ? new String[]{"<status>ok</status><t>안녕하십니까. ", "좋은 하루 보내고 계십니까?</t>", "<en>Hello. Are you having a good day?</en><src>سلام، وقت بخیر.</src>"}
                    : new String[]{"<status>ok</status><t>سلام. ", "از دیدارتان خوشوقتم.</t>", "<en>Hello. Nice to meet you.</en><src>네, 안녕하십니까. 반갑습니다.</src>"};
            out.write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n".getBytes());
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
        if (v instanceof TextView && ((TextView) v).getText().toString().equals(text)) return (TextView) v;
        if (v instanceof ViewGroup) {
            for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) {
                TextView f = find(((ViewGroup) v).getChildAt(i), text);
                if (f != null) return f;
            }
        }
        return null;
    }

    private void click(String text) {
        TextView t = find(app.getWindow().getDecorView(), text);
        assertTrue("on screen: " + text, t != null);
        ins.runOnMainSync(t::performClick);
        ins.waitForIdleSync();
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
