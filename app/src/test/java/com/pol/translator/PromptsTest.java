package com.pol.translator;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;

import org.junit.Test;

public class PromptsTest {
    @Test
    public void persianToKoreanUsesTheHighestSpeechLevelAndTheSituation() {
        String s = Prompts.system(true, Scenarios.TOP, Scenarios.ALL[3], "아드난", true);
        assertTrue(s.contains("into Korean"));
        assertTrue(s.contains("하십시오체"));
        assertTrue(s.contains("외국인등록증"));
        assertTrue(s.contains("아드난"));
        assertTrue(s.contains("<en>"));
    }

    @Test
    public void koreanToPersianUsesPersianRules() {
        String s = Prompts.system(false, Scenarios.TOP, Scenarios.ALL[0], "", false);
        assertTrue(s.contains("into Persian"));
        assertTrue(s.contains("«شما»"));
        assertFalse(s.contains("하십시오체"));
        assertFalse(s.contains("<en>"));
    }

    @Test
    public void contextComesBeforeTheUtterance() {
        String u = Prompts.user(Arrays.asList("Korean speaker: 안녕하십니까  →  سلام"), "خوبم", "- خوبم | خوبن\n", true);
        assertTrue(u.indexOf("Conversation so far") < u.indexOf("Utterance (Persian): خوبم"));
        assertTrue(u.contains("خوبن"));
        assertEquals("Utterance (Korean): 네", Prompts.user(Collections.<String>emptyList(), "네", "", false));
    }

    @Test
    public void tellsTheLanguagesApart() {
        assertEquals(Boolean.TRUE, Script.isPersian("سلام خوبی"));
        assertEquals(Boolean.FALSE, Script.isPersian("안녕하세요"));
        assertNull(Script.isPersian("OK 123"));
    }

    @Test
    public void readsAnAnswerWhileItArrives() {
        assertEquals("", Reply.soFar("<status>ok</sta", "t"));
        assertEquals("안녕", Reply.soFar("<status>ok</status><t>안녕</", "t"));
        assertNull(Reply.done("<status>ok</status><t>안녕</", "t"));
        String all = "<status>ok</status><t>안녕하십니까</t><en>Hello</en><src>سلام</src>";
        assertEquals("안녕하십니까", Reply.translation(all));
        assertEquals("Hello", Reply.done(all, "en"));
        assertEquals(Reply.WRONG, Reply.status("<status>wrong</status><t></t>"));
        assertEquals("안녕", Reply.translation("안녕"));
    }
}
