package com.pol.translator;

import static org.junit.Assert.assertEquals;

import java.util.Arrays;
import java.util.List;

import org.junit.Test;

public class ModelsTest {
    private final List<String> all = Arrays.asList("gemini-3.5-flash", "gemini-3.8-flash", "gemini-3.8-flash-lite",
            "gemini-3.8-flash-tts", "gemini-3.8-flash-lite-tts", "gemini-4-live-translate", "gemini-3.1-pro-preview",
            "gemini-3.5-transcribe", "gemini-3.9-flash-preview");

    @Test
    public void prefersTheNewestStableFlashForText() {
        assertEquals("gemini-3.8-flash", Models.rank(all, false).get(0));
        assertEquals("gemini-3.9-flash-preview", Models.rank(all, false).get(1));
    }

    @Test
    public void picksTheBestSpeechModel() {
        assertEquals(Arrays.asList("gemini-3.8-flash-tts", "gemini-3.8-flash-lite-tts"), Models.rank(all, true));
    }

    @Test
    public void trimsSilenceButKeepsAMargin() {
        byte[] pcm = new byte[3200 * 10];
        pcm[3200 * 5] = 0x10;
        pcm[3200 * 5 + 1] = 0x10;                     // one loud sample in frame 5
        assertEquals(3200 * 3, Pcm.trim(pcm, 3200, 1, 1 << 20).length);
        assertEquals(0, Pcm.trim(new byte[6400], 3200, 1, 1 << 20).length);
        assertEquals(44 + 6, Pcm.wav(new byte[6], 16000).length);
    }
}
