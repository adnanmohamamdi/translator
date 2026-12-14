package com.pol.translator;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertFalse;

import java.util.Arrays;
import java.util.Collections;

import org.junit.Test;

public class PromptsTest {
    @Test
    public void persianToKoreanUsesTheHighestSpeechLevelAndTheSituation() {
        String s = Prompts.system(true, Scenarios.TOP, Scenarios.ALL[3], "아드난");
        assertTrue(s.contains("into Korean"));
        assertTrue(s.contains("하십시오체"));
        assertTrue(s.contains("외국인등록증"));
        assertTrue(s.contains("아드난"));
    }

    @Test
    public void koreanToPersianUsesPersianRules() {
        String s = Prompts.system(false, Scenarios.TOP, Scenarios.ALL[0], "");
        assertTrue(s.contains("into Persian"));
        assertTrue(s.contains("«شما»"));
        assertFalse(s.contains("하십시오체"));
    }

    @Test
    public void contextComesBeforeTheUtterance() {
        String u = Prompts.user(Arrays.asList("Korean speaker: 안녕하십니까  →  سلام"), "خوبم", true);
        assertTrue(u.indexOf("Conversation so far") < u.indexOf("Utterance (Persian): خوبم"));
        assertEquals("Utterance (Korean): 네", Prompts.user(Collections.emptyList(), "네", false));
    }

    @Test
    public void tellsTheLanguagesApart() {
        assertEquals(Boolean.TRUE, Script.isPersian("سلام خوبی"));
        assertEquals(Boolean.FALSE, Script.isPersian("안녕하세요"));
        assertNull(Script.isPersian("OK 123"));
    }
}
