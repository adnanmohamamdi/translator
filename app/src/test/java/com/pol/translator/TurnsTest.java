package com.pol.translator;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertFalse;

import org.junit.Test;

public class TurnsTest {
    @Test
    public void doesNotCutTheSpeakerDuringAShortPause() {
        Turns t = new Turns();
        t.source(Turns.FA, "안녕하세요", 0);
        t.translation(Turns.FA, "سلام", 0);
        assertNull(t.poll(1200, 500, 900));
        Turns.Turn done = t.poll(1300, 900, 900);
        assertNotNull(done);
        assertEquals("안녕하세요", done.source);
        assertEquals("سلام", done.translation);
    }

    @Test
    public void waitsWhileTheTranslationIsStillArriving() {
        Turns t = new Turns();
        t.translation(Turns.KO, "안녕", 1000);
        assertNull(t.poll(1700, 2000, 900));
        t.translation(Turns.KO, "하세요", 1400);
        assertEquals("안녕하세요", t.poll(2600, 2900, 900).translation);
    }

    @Test
    public void theSilentSessionsTranscriptDoesNotLeakIntoTheReply() {
        Turns t = new Turns();
        t.source(Turns.FA, "سلام", 0);      // Persian heard by the to-Persian session
        t.source(Turns.KO, "سلام", 0);
        t.translation(Turns.KO, "안녕하세요", 0);
        assertEquals("سلام", t.poll(2000, 2000, 900).source);
        assertEquals("", t.liveSource(Turns.FA));
    }

    @Test
    public void noiseWithoutTranslationProducesNothing() {
        Turns t = new Turns();
        t.source(Turns.FA, "음", 0);
        assertNull(t.poll(7000, 7000, 900));
        assertFalse(t.pending());
        assertEquals("", t.liveSource(Turns.FA));
    }
}
