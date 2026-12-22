package com.pol.translator;

import java.util.HashMap;
import java.util.Map;

/**
 * Helps the phone's own translator, which knows neither spoken Persian nor Korean speech levels:
 * checked translations for everyday sentences, cleaner input, and formal Korean endings. Pure Java.
 */
final class Phrasebook {

    /** Variants separated by | , then the checked Korean (highest speech level). */
    private static final String[][] TO_KOREAN = {
            {"سلام|درود|سلام علیکم", "안녕하십니까?"},
            {"سلام خوبی|سلام خوبید|سلام خوب هستید|سلام حالتون چطوره|سلام حال شما چطور است|سلام چطوری|سلام چطورید", "안녕하십니까? 잘 지내고 계십니까?"},
            {"خوبی|خوبید|خوب هستید|چطوری|چطورید|حالتون چطوره|حالت چطوره|حال شما چطور است|حال شما خوب است|حالتون خوبه", "잘 지내고 계십니까?"},
            {"سلام وقت بخیر|وقت بخیر|سلام روز بخیر|روز بخیر", "안녕하십니까? 좋은 하루 되십시오."},
            {"صبح بخیر|سلام صبح بخیر", "안녕하십니까? 좋은 아침입니다."},
            {"شب بخیر", "안녕히 주무십시오."},
            {"خوبم|من خوبم|خوبم ممنون|خوبم مرسی|ممنون خوبم|مرسی خوبم", "네, 잘 지내고 있습니다. 감사합니다."},
            {"ممنون|ممنونم|مرسی|متشکرم|سپاسگزارم|تشکر|خیلی ممنون|خیلی ممنونم|دستتون درد نکنه|دست شما درد نکند", "대단히 감사합니다."},
            {"خواهش میکنم|خواهش می کنم", "천만의 말씀입니다."},
            {"ببخشید|معذرت میخوام|معذرت می خواهم|عذر میخوام|عذر می خواهم|متاسفم|شرمنده", "죄송합니다."},
            {"خداحافظ|خدانگهدار|خدا حافظ", "안녕히 계십시오."},
            {"خسته نباشید|خسته نباشی", "수고 많으십니다."},
            {"بله|آره|اره", "네, 그렇습니다."},
            {"نه|نخیر|خیر", "아닙니다."},
            {"باشه|چشم|حتما", "네, 알겠습니다."},
            {"فهمیدم|متوجه شدم", "네, 이해했습니다."},
            {"نفهمیدم|متوجه نشدم|نمی فهمم|متوجه نمی شوم", "죄송하지만 이해하지 못했습니다."},
            {"نمی دانم|نمیدونم|نمی دونم", "잘 모르겠습니다."},
            {"لطفا کمک کنید|کمک کنید|میشه کمک کنید|میشه کمکم کنید|می توانید کمک کنید|لطفا کمکم کنید", "도와주시겠습니까?"},
            {"اسم شما چیست|اسمتون چیه|اسم شما چیه", "성함이 어떻게 되십니까?"},
            {"قیمتش چقدره|چقدر میشه|چنده|قیمتش چند است|این چنده|این چقدره", "얼마입니까?"},
            {"کجاست|کجاس", "어디에 있습니까?"},
            {"دستشویی کجاست|دستشویی کجاس|سرویس بهداشتی کجاست", "화장실이 어디에 있습니까?"},
            {"یک لحظه|یه لحظه|یک لحظه لطفا|یه لحظه لطفا|لطفا صبر کنید", "잠시만 기다려 주십시오."},
    };

    private static final String[][] TO_PERSIAN = {
            {"안녕하세요|안녕하십니까|네 안녕하세요|네 안녕하십니까|안녕", "سلام."},
            {"안녕하세요 반갑습니다|안녕하십니까 반갑습니다|네 안녕하십니까 반갑습니다", "سلام، از دیدن شما خوشوقتم."},
            {"반갑습니다|만나서 반갑습니다|만나서 반가워요|만나 뵙게 되어 반갑습니다", "از دیدن شما خوشوقتم."},
            {"감사합니다|고맙습니다|고마워요|감사해요|대단히 감사합니다|정말 감사합니다", "متشکرم."},
            {"죄송합니다|미안합니다|미안해요|죄송해요", "ببخشید."},
            {"실례합니다|저기요", "ببخشید (برای جلب توجه)."},
            {"괜찮습니다|괜찮아요", "اشکالی ندارد."},
            {"네|예|네 네", "بله."},
            {"네 알겠습니다|알겠습니다|알겠어요|네 알겠어요", "بله، متوجه شدم."},
            {"아니요|아닙니다|아니에요", "خیر."},
            {"잠시만요|잠깐만요|잠시만 기다려 주세요|잠깐만 기다려 주세요|잠시만 기다려 주십시오", "لطفاً یک لحظه صبر کنید."},
            {"안녕히 가세요|안녕히 계세요|안녕히 가십시오|안녕히 계십시오", "خداحافظ."},
            {"수고하세요|수고하셨습니다|수고 많으셨습니다|수고하십니다|수고 많으십니다", "خسته نباشید."},
            {"잘 지내세요|잘 지내셨어요|잘 지내십니까|잘 지내셨습니까", "حالتان چطور است؟"},
            {"어떻게 오셨어요|어떻게 오셨습니까|무엇을 도와드릴까요|뭘 도와드릴까요", "چه کمکی از من برمی‌آید؟"},
            {"성함이 어떻게 되세요|성함이 어떻게 되십니까|이름이 뭐예요|이름이 뭐에요", "اسم شما چیست؟"},
            {"식사하셨어요|밥 먹었어요|식사하셨습니까|밥 드셨어요", "غذا خورده‌اید؟ (احوال‌پرسی)"},
            {"어디에서 오셨어요|어디서 오셨어요|어느 나라에서 오셨어요|어느 나라 사람이에요", "اهل کدام کشور هستید؟"},
    };

    private static final Map<String, String> KO = new HashMap<>(), FA = new HashMap<>();

    static {
        for (Scenarios.Scenario s : Scenarios.ALL) {
            for (String[] p : s.phrases) {
                KO.put(key(p[0]), p[1]);
                FA.put(key(p[1]), p[0]);
            }
        }
        for (String[] p : TO_KOREAN) for (String v : p[0].split("\\|")) KO.put(key(v), p[1]);
        for (String[] p : TO_PERSIAN) for (String v : p[0].split("\\|")) FA.put(key(v), p[1]);
    }

    /** A checked translation of exactly this sentence, or null. Never a merely similar one. */
    static String find(String text, boolean fromPersian) {
        return (fromPersian ? KO : FA).get(key(text));
    }

    private static String key(String s) {
        return letters(s).replaceAll("[\\u064B-\\u0652\\u0640]", "").replace('\u200c', ' ')
                .replaceAll("[\\p{Punct}؟،؛«»…·]", " ").replaceAll("\\s+", "");
    }

    private static String letters(String s) {
        return s.replace('ي', 'ی').replace('ك', 'ک').replace('ۀ', 'ه').replace("هٔ", "ه").replace('أ', 'ا');
    }

    // ---------------------------------------------------------------- input for the translator

    /** Spoken Persian → written Persian, whole words only. */
    private static final String[][] WRITTEN = {
            {"میخوام", "می‌خواهم"}, {"می‌خوام", "می‌خواهم"}, {"میخوای", "می‌خواهی"}, {"میخواید", "می‌خواهید"},
            {"میخواین", "می‌خواهید"}, {"میخواد", "می‌خواهد"}, {"میخوان", "می‌خواهند"}, {"میخوایم", "می‌خواهیم"},
            {"نمیخوام", "نمی‌خواهم"}, {"نمی‌خوام", "نمی‌خواهم"}, {"میشه", "می‌شود"}, {"می‌شه", "می‌شود"},
            {"نمیشه", "نمی‌شود"}, {"نمی‌شه", "نمی‌شود"}, {"میتونم", "می‌توانم"}, {"می‌تونم", "می‌توانم"},
            {"میتونید", "می‌توانید"}, {"می‌تونید", "می‌توانید"}, {"میتونین", "می‌توانید"}, {"میتونی", "می‌توانی"},
            {"نمیتونم", "نمی‌توانم"}, {"نمی‌تونم", "نمی‌توانم"}, {"میدونم", "می‌دانم"}, {"میدونید", "می‌دانید"},
            {"نمیدونم", "نمی‌دانم"}, {"نمی‌دونم", "نمی‌دانم"}, {"میرم", "می‌روم"}, {"می‌رم", "می‌روم"},
            {"میری", "می‌روی"}, {"میرید", "می‌روید"}, {"میره", "می‌رود"}, {"میریم", "می‌رویم"}, {"میام", "می‌آیم"},
            {"میاد", "می‌آید"}, {"میاید", "می‌آیید"}, {"میگم", "می‌گویم"}, {"میگه", "می‌گوید"}, {"میگید", "می‌گویید"},
            {"بگم", "بگویم"}, {"بگید", "بگویید"}, {"بگین", "بگویید"}, {"میدم", "می‌دهم"}, {"میدید", "می‌دهید"},
            {"بدید", "بدهید"}, {"بدین", "بدهید"}, {"برم", "بروم"}, {"بیام", "بیایم"}, {"بشه", "بشود"},
            {"چیه", "چیست"}, {"کیه", "کیست"}, {"کجاس", "کجاست"}, {"چنده", "چند است"}, {"چقدره", "چقدر است"},
            {"چطوره", "چطور است"}, {"خوبه", "خوب است"}, {"اینجاس", "اینجا است"}, {"هستش", "است"}, {"اون", "آن"},
            {"اونجا", "آنجا"}, {"اینو", "این را"}, {"اونو", "آن را"}, {"منو", "من را"}, {"یه", "یک"}, {"دیگه", "دیگر"},
            {"اگه", "اگر"}, {"واسه", "برای"}, {"رو", "را"}, {"تون", "تان"}, {"خونه", "خانه"}, {"نون", "نان"},
            {"الان", "اکنون"}, {"بفرستید", "بفرستید"}, {"آره", "بله"}, {"مرسی", "متشکرم"}, {"همدیگه", "یکدیگر"},
    };
    private static final Map<String, String> WORDS = new HashMap<>();

    static {
        for (String[] w : WRITTEN) WORDS.put(w[0], w[1]);
    }

    private static final String ASKS = "آیا|چطور|چطوره|چگونه|کجا|کجاس|کجاست|چنده|چقدره|چیه|کیه|چند|چقدر|چرا|کی|چه|چی|چیست|کیست|کدام|چندتا|مگر";

    static String prepare(String text, boolean persian) {
        String s = letters(text.trim());
        if (!persian) {
            if (s.matches(".*[.?!]$")) return s;
            return s + (s.matches(".*(까|나요|가요|래요|죠|을까요|니)$") ? "?" : ".");
        }
        StringBuilder b = new StringBuilder();
        boolean asks = false;
        String[] in = s.split("\\s+");
        for (int i = 0; i < in.length; i++) {
            String w = in[i], out = WORDS.get(w);
            // "میشه/می‌تونید …" at the start is a request, i.e. a question
            if (i == 0 && w.matches("می‌?شه|می‌?شود|می‌?تون.*|می‌?توان.*|ممکن.*|اجازه")) asks = true;
            if (w.matches(ASKS)) asks = true;
            if (b.length() > 0) b.append(' ');
            b.append(out == null ? w : out);
            if (i == 0 && in.length > 1 && w.equals("سلام")) b.append('،');
        }
        s = b.toString();
        return s.matches(".*[.؟!]$") ? s : s + (asks ? "؟" : ".");
    }

    /** Cuts long speech into parts of at most max UTF-8 bytes, at sentence ends or spaces. */
    static java.util.List<String> split(String text, int max) {
        java.util.List<String> out = new java.util.ArrayList<>();
        StringBuilder part = new StringBuilder();
        for (String w : text.trim().split("\\s+")) {
            int size = (part + " " + w).getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
            boolean sentence = part.length() > 0 && ".?!؟".indexOf(part.charAt(part.length() - 1)) >= 0 && size > max / 2;
            if (part.length() > 0 && (size > max || sentence)) {
                out.add(part.toString());
                part.setLength(0);
            }
            if (part.length() > 0) part.append(' ');
            part.append(w);
        }
        if (part.length() > 0) out.add(part.toString());
        return out;
    }

    private static final String VERBS = "است|هستم|هستید|هستیم|هستند|نیست|نیستم|دارم|دارید|داریم|دارند|دارد|ندارم|ندارد|کردم|کردیم|کردید|"
            + "کردند|شد|شدم|شده|کنید|کنم|بودم|بود|بودیم|بودند|رفتم|رفتیم|آمدم|آمدیم|گفتم|گفتند|گفت|می\\S*(م|ید|یم|ند|د)";
    private static final String GOES_ON = "که|و|ولی|اما|تا|چون|اگر|یا|بود|شد|باشد|است|نیست|بودم|بودند|را|رو|یا";

    /**
     * Puts full stops into long speech, which recognizers deliver without any; translators mix the sentences up
     * otherwise. Only at places that are almost certainly ends of sentences.
     */
    private static boolean request(String[] w, int i) {
        if (!w[i].matches("می‌?شه|می‌?شود|ممکنه|می‌?تونید|می‌?تونین|می‌?توانید")) return false;
        for (int k = i + 1; k < w.length && k < i + 9; k++) if (w[k].matches("(ب|ن)\\S+(م|ید|ین|یم)|کنید|کنم|کنین|باشم")) return true;
        return false;
    }

    static String sentences(String text, boolean persian) {
        if (text.length() < 45 || text.matches(".*[.؟?!].+")) return text;
        if (!persian) {
            StringBuilder b = new StringBuilder();
            for (String w : text.split("\\s+")) {
                if (b.length() > 0) b.append(' ');
                b.append(w);
                if (w.length() < 2) continue;
                char before = w.charAt(Math.max(0, w.length() - 3));
                boolean formalEnd = w.length() > 2 && before >= 0xAC00 && before <= 0xD7A3 && (before - 0xAC00) % 28 == 17;   // …ㅂ
                if (formalEnd && w.endsWith("니까") || w.matches(".*(나요|가요|까요|래요|실까요)")) b.append('?');
                else if (formalEnd && w.endsWith("니다") || w.matches(".*(어요|아요|해요|에요|예요|세요|네요|군요|거든요|십시오|데요|죠|게요|워요|와요|려요)")) b.append('.');
            }
            return b.toString();
        }
        StringBuilder b = new StringBuilder();
        String[] w = text.split("\\s+");
        int since = 0;
        boolean dependent = false, asks = false;
        for (int i = 0; i < w.length; i++) {
            if (since >= 4 && request(w, i)) {           // "… میشه پنجشنبه بیام": a new sentence, and a question
                b.append('.');
                since = 0;
                dependent = false;
                asks = false;
            }
            if (b.length() > 0) b.append(' ');
            b.append(w[i]);
            since++;
            if (request(w, i) || since == 1 && w[i].matches("آیا|چرا|چطور|چگونه|کجا|چند|چقدر")) asks = true;
            if (w[i].matches("که|اگر|اگه|وقتی|چون|زیرا|هرچند|گرچه")) dependent = true;
            boolean verb = w[i].matches(VERBS);
            boolean progressive = w[i].matches("دارم|دارید|داریم|دارند|دارد|داری");
            boolean goesOn = i + 1 < w.length && (w[i + 1].startsWith("می") || w[i + 1].startsWith("نمی")
                    ? progressive : w[i + 1].matches(GOES_ON));
            if (verb && since >= 4 && !dependent && i + 1 < w.length && !goesOn) {
                b.append(asks ? '؟' : '.');
                since = 0;
                asks = false;
            } else if (verb && dependent) {
                dependent = false;                       // the next verb ends the sentence
            }
        }
        if (asks) b.append('؟');
        return b.toString();
    }

    // ---------------------------------------------------------------- Korean speech level

    /** Words the translator gets wrong although the Persian is clear. */
    static String corrected(String persian, String korean) {
        if (persian.contains("استاد")) korean = korean.replace("선생님", "교수님");
        if (persian.contains("جلسه") && !persian.contains("کلاس")) {
            korean = korean.replace("수업이 ", "회의가 ").replace("수업을 ", "회의를 ").replace("수업은 ", "회의는 ").replace("수업", "회의");
        }
        if (persian.contains("دفاع")) korean = korean.replace("논문 발표", "논문 심사").replace("방어", "논문 심사");
        return korean;
    }

    private static final String[][] RESPECT = {
            {"تو", "شما"}, {"هستی", "هستید"}, {"داری", "دارید"}, {"کردی", "کردید"}, {"رفتی", "رفتید"}, {"گفتی", "فرمودید"},
            {"می‌خواهی", "می‌خواهید"}, {"می‌کنی", "می‌کنید"}, {"می‌توانی", "می‌توانید"}, {"می‌روی", "تشریف می‌برید"}, {"می‌دانی", "می‌دانید"},
            {"می‌گویی", "می‌فرمایید"}, {"بگو", "بفرمایید"}, {"بیا", "تشریف بیاورید"}, {"برو", "تشریف ببرید"}, {"بده", "بدهید"}, {"باش", "باشید"},
            {"ببین", "ملاحظه بفرمایید"}, {"صبرکن", "صبر کنید"}, {"مامان", "مادر"}, {"بابا", "پدر"}, {"الان", "اکنون"}, {"اینجوری", "این‌گونه"},
            {"چطوری", "چگونه"}, {"ببخش", "ببخشید"}, {"خودت", "خودتان"}, {"برات", "برایتان"}, {"بهت", "به شما"},
    };
    private static final Map<String, String> RESPECTFUL = new HashMap<>();

    static {
        for (String[] w : RESPECT) RESPECTFUL.put(w[0], w[1]);
    }

    /** Formal, respectful Persian: no spoken forms, and the listener is always شما. */
    static String polite(String s) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("[\\u0600-\\u06FF\\u200c]+").matcher(s);
        StringBuffer b = new StringBuffer();
        while (m.find()) {
            String w = m.group(), tail = "";
            while (!w.isEmpty() && "،؛؟".indexOf(w.charAt(w.length() - 1)) >= 0) {
                tail = w.charAt(w.length() - 1) + tail;
                w = w.substring(0, w.length() - 1);
            }
            String r = RESPECTFUL.get(w);
            if (r == null && !w.equals("رو") && !w.equals("تون")) r = WORDS.get(w);      // "رو" may also mean "on"
            // "… کن." at the end of a sentence is a command
            boolean last = m.end() == s.length() || ".!؟".indexOf(s.charAt(m.end())) >= 0 || !tail.isEmpty();
            if (r == null && w.equals("کن") && last) r = "کنید";
            m.appendReplacement(b, java.util.regex.Matcher.quoteReplacement((r == null ? w : r) + tail));
        }
        m.appendTail(b);
        return b.toString();
    }

    /** Turns polite 해요체 endings into 하십시오체, only where that is certain. */
    static String formal(String s) {
        s = s.replace("안녕하세요", "안녕하십니까").replace("여보세요", "\u0001");
        s = s.replaceAll("(^|[ ,.?!\"])나는 ", "$1저는 ").replaceAll("(^|[ ,.?!\"])내가 ", "$1제가 ")
                .replaceAll("(^|[ ,.?!\"])나를 ", "$1저를 ").replaceAll("(^|[ ,.?!\"])내 ", "$1제 ")
                .replaceAll("(^|[ ,.?!\"])우리는 ", "$1저희는 ");
        StringBuilder out = new StringBuilder();
        int from = 0;
        for (int i = 0; i <= s.length(); i++) {
            boolean stop = i == s.length() || ".?!".indexOf(s.charAt(i)) >= 0;
            if (!stop) continue;
            boolean q = i < s.length() && s.charAt(i) == '?';
            out.append(ending(s.substring(from, i), q));
            if (i < s.length()) out.append(s.charAt(i));
            from = i + 1;
        }
        return out.toString().replace("\u0001", "여보세요");
    }

    private static String ending(String s, boolean q) {
        String da = q ? "까" : "다";
        if (!s.endsWith("요") || s.length() < 2) return s;
        String[][] fixed = {
                {"거예요", "것입니" + da}, {"거에요", "것입니" + da},
                {"이에요", "입니" + da}, {"이예요", "입니" + da}, {"예요", "입니" + da}, {"아니에요", "아닙니" + da},
                {"해요", "합니" + da}, {"돼요", "됩니" + da}, {"되요", "됩니" + da},
                {"거든요", "기 때문입니다"}, {"될까요", "되겠습니까"},
                {"해서요", "하기 때문입니다"}, {"있어서요", "있기 때문입니다"}, {"없어서요", "없기 때문입니다"},
                {"할게요", "하겠습니다"}, {"드릴게요", "드리겠습니다"},
        };
        if (s.endsWith("아니에요")) return s.substring(0, s.length() - 4) + "아닙니" + da;
        String[][] asks = {{"한가요", "합니까"}, {"인가요", "입니까"}, {"하나요", "합니까"}, {"되나요", "됩니까"}, {"건가요", "겁니까"}};
        if (q) {
            for (String[] f : asks) if (s.endsWith(f[0])) return s.substring(0, s.length() - f[0].length()) + f[1];
            if (s.endsWith("나요") && s.length() > 2) {
                char c = s.charAt(s.length() - 3);
                int tail = c >= 0xAC00 && c <= 0xD7A3 ? (c - 0xAC00) % 28 : 0;
                if (tail != 0 && tail != 8) return s.substring(0, s.length() - 2) + "습니까";
            }
        }
        if (s.endsWith("네요")) return s;                              // an exclamation: leave it
        if (s.endsWith("세요")) {
            String stem = s.substring(0, s.length() - 2);
            if (q) return stem + "십니까";
            return stem.endsWith("주") || stem.endsWith("하") ? stem + "십시오" : s;
        }
        for (String[] f : fixed) if (s.endsWith(f[0])) return s.substring(0, s.length() - f[0].length()) + f[1];
        // 있어요, 좋아요, 했어요 …: a stem ending in a consonant other than ㄹ simply takes 습니다
        if ((s.endsWith("어요") || s.endsWith("아요")) && s.length() > 2) {
            char c = s.charAt(s.length() - 3);
            int tail = c >= 0xAC00 && c <= 0xD7A3 ? (c - 0xAC00) % 28 : 0;
            if (tail != 0 && tail != 8) return s.substring(0, s.length() - 2) + "습니" + da;
        }
        return s;
    }
}
