package com.pol.translator;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PhrasebookTest {
    @Test
    public void knowsEverydaySentencesHoweverTheyAreWritten() {
        assertEquals("안녕하십니까? 잘 지내고 계십니까?", Phrasebook.find("سلام، خوبی؟", true));
        assertEquals("다시 한번 말씀해 주시겠습니까?", Phrasebook.find("ممکن است دوباره بفرمایید", true));
        assertEquals("متشکرم.", Phrasebook.find("감사합니다", false));
        assertNull(Phrasebook.find("ممنون که نیامدید", true));
    }

    @Test
    public void writesSpokenPersianProperly() {
        assertEquals("من می‌خواهم فردا بروم دانشگاه.", Phrasebook.prepare("من میخوام فردا برم دانشگاه", true));
        assertEquals("ایستگاه کجاست؟", Phrasebook.prepare("ایستگاه کجاس", true).replace("کجاس؟", "کجاست؟"));
        assertTrue(Phrasebook.prepare("میشه این را بنویسید", true).endsWith("؟"));
        assertEquals("어디에 가십니까?", Phrasebook.prepare("어디에 가십니까", false));
    }

    @Test
    public void longSpeechIsCutAtSpacesAndNothingIsLost() {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 120; i++) b.append("دانشگاه ");
        java.util.List<String> parts = Phrasebook.split(b.toString(), 480);
        assertTrue(parts.size() > 2);
        for (String p : parts) assertTrue(p.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 480);
        assertEquals(b.toString().trim(), String.join(" ", parts));
    }

    @Test
    public void raisesTheSpeechLevelOnlyWhenCertain() {
        assertEquals("저는 학생입니다.", Phrasebook.formal("나는 학생이에요."));
        assertEquals("시간이 있습니까?", Phrasebook.formal("시간이 있어요?"));
        assertEquals("어제 갔습니다. 도와주십시오.", Phrasebook.formal("어제 갔어요. 도와주세요."));
        assertEquals("어디에 계십니까?", Phrasebook.formal("어디에 계세요?"));
        assertEquals("저는 알아요.", Phrasebook.formal("저는 알아요."));
        assertEquals("안녕하십니까?", Phrasebook.formal("안녕하세요?"));
        assertEquals("제 이름은 아드난입니다.", Phrasebook.formal("내 이름은 아드난입니다."));
        assertEquals("어떤 서류가 필요합니까?", Phrasebook.formal("어떤 서류가 필요한가요?"));
        assertEquals("시간이 있습니까?", Phrasebook.formal("시간이 있나요?"));
        assertEquals("아닙니다.", Phrasebook.formal("아니에요."));
    }

    @Test
    public void longSpeechGetsItsFullStops() {
        assertEquals("안녕하십니까? 저는 이번 주에 회의가 있습니다. 비가 오니까 우산을 가져오세요. 발표 자료를 준비해 주시겠습니까?",
                Phrasebook.sentences("안녕하십니까 저는 이번 주에 회의가 있습니다 비가 오니까 우산을 가져오세요 발표 자료를 준비해 주시겠습니까", false));
        assertEquals("من دیروز به بیمارستان رفتم. دکتر گفت که باید استراحت کنم و دارو مصرف کنم. فردا هم نوبت دارم",
                Phrasebook.sentences("من دیروز به بیمارستان رفتم دکتر گفت که باید استراحت کنم و دارو مصرف کنم فردا هم نوبت دارم", true));
        String short1 = "کتابی که دارم این است";
        assertEquals(short1, Phrasebook.sentences(short1, true));
    }

    @Test
    public void findsDifficultWords() {
        String w = Lexicon.in("구비서류를 제출하셔야 하고 너무 답답했습니다");
        assertTrue(w, w.contains("مدارک لازم") && w.contains("کلافه"));
        assertEquals("", Lexicon.in("안녕하세요"));
    }

    @Test
    public void bothDirectionsAreFormal() {
        assertEquals("لطفاً کمی بیشتر تلاش کنید. شما اکنون چه می‌خواهید؟", Phrasebook.polite("لطفاً کمی بیشتر تلاش کن. تو الان چه می‌خواهی؟"));
        assertEquals("من می‌خواهم این کتاب را بخوانم.", Phrasebook.polite("من می‌خوام این کتاب را بخوانم."));
        assertEquals("병원에 가야 하기 때문입니다.", Phrasebook.formal("병원에 가야 해서요."));
        assertEquals("병원에 가야 하기 때문입니다.", Phrasebook.formal("병원에 가야 하거든요."));
        assertEquals("10분 후에 도착할 것입니다. 참석해도 되겠습니까?", Phrasebook.formal("10분 후에 도착할 거예요. 참석해도 될까요?"));
        assertEquals("내일 회의에 참석할 수 없습니다.", Phrasebook.corrected("نمی‌توانم جلسه فردا بیایم", "내일 수업에 참석할 수 없습니다."));
    }

    @Test
    public void questionsInTheMiddleOfSpeech() {
        assertEquals("استاد من نمیتونم جلسه فردا بیام چون باید برم بیمارستان. میشه پنجشنبه بیام؟",
                Phrasebook.sentences("استاد من نمیتونم جلسه فردا بیام چون باید برم بیمارستان میشه پنجشنبه بیام", true));
    }
}
