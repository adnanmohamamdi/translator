package com.pol.translator;

import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ScenariosTest {
    @Test
    public void everyKoreanPhraseUsesTheHighestSpeechLevel() {
        for (Scenarios.Scenario s : Scenarios.ALL) {
            for (String[] p : s.phrases) {
                String ko = p[1].replaceAll("[.?!\\s]+$", "");
                assertTrue(p[1], ko.endsWith("니다") || ko.endsWith("니까") || ko.endsWith("시오"));
                assertTrue(p[1], !ko.contains("요."));
            }
        }
    }

    @Test
    public void situationsGoIntoThePrompt() {
        assertTrue(Scenarios.ALL[2].prompt().contains("처방전"));
        assertTrue(Scenarios.koreanRule(Scenarios.TOP).contains("하십시오체"));
    }
}
