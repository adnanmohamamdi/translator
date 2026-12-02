package com.pol.translator;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import org.vosk.Model;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Offline speech-recognition models (Vosk): download once, then everything works without internet.
 * Persian: vosk-model-small-fa-0.42 (53 MB), Korean: vosk-model-small-ko-0.22 (82 MB).
 */
final class VoskModels {

    interface Progress {
        void onProgress(String message, boolean done, boolean ok);
    }

    private static final String FA_URL = "https://alphacephei.com/vosk/models/vosk-model-small-fa-0.42.zip";
    private static final String KO_URL = "https://alphacephei.com/vosk/models/vosk-model-small-ko-0.22.zip";

    private static volatile Model fa;
    private static volatile Model ko;
    private static volatile String loadError;
    private static volatile boolean busy;

    private VoskModels() {
    }

    static File dir(Context c, Lang l) {
        return new File(c.getFilesDir(), "vosk/" + (l == Lang.KO ? "ko" : "fa"));
    }

    static boolean downloaded(Context c, Lang l) {
        return new File(dir(c, l), ".ready").exists();
    }

    static boolean bothDownloaded(Context c) {
        return downloaded(c, Lang.FA) && downloaded(c, Lang.KO);
    }

    static Model model(Lang l) {
        return l == Lang.KO ? ko : fa;
    }

    /** Both models loaded in memory and ready to listen. */
    static boolean ready() {
        return fa != null && ko != null;
    }

    static boolean ready(Lang l) {
        return model(l) != null;
    }

    static String loadError() {
        return loadError;
    }

    static boolean busy() {
        return busy;
    }

    static String status(Context c) {
        if (busy) return "در حال آماده‌سازی…";
        boolean f = downloaded(c, Lang.FA), k = downloaded(c, Lang.KO);
        if (loadError != null) return "خطا در بارگذاری: " + loadError;
        if (ready()) return "آماده ✓ (فارسی و کره‌ای، بدون اینترنت)";
        if (f && k) return "دانلود شده؛ در حال بارگذاری…";
        if (!f && !k) return "دانلود نشده (حدود ۱۳۵ مگابایت، یک بار)";
        return "ناقص: " + (f ? "فارسی ✓ کره‌ای ✗" : "کره‌ای ✓ فارسی ✗");
    }

    /** Downloads what's missing, then loads both models (background thread). */
    static void prepare(final Context ctx, final Progress p) {
        if (busy) return;
        busy = true;
        final Context c = ctx.getApplicationContext();
        final Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            boolean ok = true;
            String msg = "";
            try {
                for (Lang l : new Lang[]{Lang.FA, Lang.KO}) {
                    if (!downloaded(c, l)) download(c, l, main, p);
                }
                main.post(() -> p.onProgress("در حال بارگذاری مدل‌های گفتار…", false, true));
                load(c);
                msg = "آماده ✓ (فارسی و کره‌ای، بدون اینترنت)";
            } catch (Throwable t) {
                ok = false;
                msg = "ناموفق: " + t.getMessage();
                if (t instanceof UnsatisfiedLinkError || t instanceof NoClassDefFoundError) loadError = t.toString();
            } finally {
                busy = false;
            }
            final boolean fok = ok;
            final String fmsg = msg;
            main.post(() -> p.onProgress(fmsg, true, fok));
        }, "pol-vosk-prepare").start();
    }

    /** Loads already-downloaded models into memory (background thread). */
    static synchronized void load(Context c) throws IOException {
        try {
            if (fa == null && downloaded(c, Lang.FA)) fa = new Model(dir(c, Lang.FA).getAbsolutePath());
            if (ko == null && downloaded(c, Lang.KO)) ko = new Model(dir(c, Lang.KO).getAbsolutePath());
            loadError = null;
        } catch (IOException e) {
            loadError = e.getMessage();
            throw e;
        }
    }

    private static void download(Context c, final Lang l, Handler main, final Progress p) throws IOException {
        String url = l == Lang.KO ? KO_URL : FA_URL;
        File target = dir(c, l);
        deleteTree(target);
        File zip = new File(c.getCacheDir(), "vosk-" + (l == Lang.KO ? "ko" : "fa") + ".zip");

        HttpURLConnection conn = open(url);
        long total = conn.getContentLengthLong();
        long got = 0;
        long lastPost = 0;
        try (InputStream in = new BufferedInputStream(conn.getInputStream());
             OutputStream out = new FileOutputStream(zip)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                got += n;
                long now = System.currentTimeMillis();
                if (now - lastPost > 400) {
                    lastPost = now;
                    final String m = "دانلود مدل گفتار " + l.label + ": "
                            + (total > 0 ? (got * 100 / total) + "٪" : (got / (1024 * 1024)) + " مگابایت");
                    main.post(() -> p.onProgress(m, false, true));
                }
            }
        } finally {
            conn.disconnect();
        }
        if (total > 0 && got < total) throw new IOException("دانلود ناقص ماند؛ اینترنت را بررسی و دوباره امتحان کنید");

        main.post(() -> p.onProgress("باز کردن مدل گفتار " + l.label + "…", false, true));
        File tmp = new File(target.getParentFile(), target.getName() + ".tmp");
        deleteTree(tmp);
        if (!tmp.mkdirs() && !tmp.isDirectory()) throw new IOException("ساخت پوشه ممکن نشد");
        String canonTmp = tmp.getCanonicalPath();
        try (ZipInputStream zin = new ZipInputStream(new BufferedInputStream(new java.io.FileInputStream(zip)))) {
            ZipEntry e;
            byte[] buf = new byte[64 * 1024];
            while ((e = zin.getNextEntry()) != null) {
                String name = e.getName();
                int slash = name.indexOf('/');
                if (slash < 0) continue;                    // files must be inside the top folder
                String rel = name.substring(slash + 1);
                if (rel.isEmpty()) continue;
                File f = new File(tmp, rel);
                if (!f.getCanonicalPath().startsWith(canonTmp + File.separator)) continue;   // zip-slip guard
                if (e.isDirectory()) {
                    f.mkdirs();
                    continue;
                }
                File parent = f.getParentFile();
                if (parent != null) parent.mkdirs();
                try (OutputStream out = new FileOutputStream(f)) {
                    int n;
                    while ((n = zin.read(buf)) > 0) out.write(buf, 0, n);
                }
            }
        }
        zip.delete();
        if (!tmp.renameTo(target)) throw new IOException("جابجایی پوشهٔ مدل ممکن نشد");
        if (!new File(target, ".ready").createNewFile() && !new File(target, ".ready").exists()) {
            throw new IOException("ثبت مدل ممکن نشد");
        }
    }

    private static HttpURLConnection open(String url) throws IOException {
        for (int i = 0; i < 5; i++) {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setInstanceFollowRedirects(true);
            int code = c.getResponseCode();
            if (code >= 300 && code < 400) {
                String loc = c.getHeaderField("Location");
                c.disconnect();
                if (loc == null) throw new IOException("HTTP " + code);
                url = new URL(new URL(url), loc).toString();
                continue;
            }
            if (code != 200) {
                c.disconnect();
                throw new IOException("دانلود ممکن نشد (HTTP " + code + ")");
            }
            return c;
        }
        throw new IOException("تغییر مسیرهای زیاد");
    }

    private static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }
}
