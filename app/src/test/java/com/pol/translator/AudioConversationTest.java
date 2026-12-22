package com.pol.translator;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.junit.Before;
import org.junit.Test;

/** Whole conversations from (synthetic) sound to the phone's voice. */
public class AudioConversationTest {
    private final Random rnd = new Random(1);
    private final List<byte[]> heard = new ArrayList<>();
    private final List<AudioConversation.Interpreter.Callback> calls = new ArrayList<>();
    private final List<Boolean> cancelled = new ArrayList<>();
    private final List<String> contexts = new ArrayList<>(), said = new ArrayList<>(), messages = new ArrayList<>();
    private final List<Conversation.Turn> cards = new ArrayList<>();
    private final List<Runnable> later = new ArrayList<>();
    private Runnable spoken;
    private double noise = 60;
    private int phase;
    private boolean answering = true;
    private AudioConversation c;

    /** @param loud 0 for silence */
    private void sound(int ms, double loud) {
        for (int k = 0; k < ms / 20; k++) {
            byte[] f = new byte[Segmenter.FRAME];
            for (int i = 0; i < 320; i++) {
                double syllable = loud == 0 ? 0 : 0.25 + 0.75 * Math.abs(Math.sin(phase / 16000.0 * Math.PI * 4));
                double v = rnd.nextGaussian() * noise + loud * syllable * Math.sin(phase++ * 0.09);
                short s = (short) Math.max(-32000, Math.min(32000, v));
                f[2 * i] = (byte) s;
                f[2 * i + 1] = (byte) (s >> 8);
            }
            c.feed(f);
        }
    }

    private void talk(int ms) { sound(ms, 4000); }
    private void quiet(int ms) { sound(ms, 0); }

    private static String answer(String lang, String src, String t) {
        return "<lang>" + lang + "</lang><src>" + src + "</src><t>" + t + "</t><en>x</en>";
    }

    private void finishSpeaking() {
        spoken.run();
        List<Runnable> l = new ArrayList<>(later);
        later.clear();
        for (Runnable r : l) r.run();
    }

    @Before
    public void setUp() {
        c = new AudioConversation(new AudioConversation.Mic() {
            @Override public void open() { }
            @Override public void close() { }
        }, new Conversation.Voice() {
            @Override public boolean say(String text, boolean korean, Runnable done) {
                assertFalse("never talks over someone", c.hearing());
                said.add(text);
                spoken = done;
                return true;
            }
            @Override public void stop() { }
        }, (pcm, mode, system, context, cb) -> {
            heard.add(pcm);
            calls.add(cb);
            contexts.add(context);
            final int n = cancelled.size();
            cancelled.add(false);
            if (answering) cb.onDone(answer("fa", "s" + heard.size(), "t" + heard.size()));
            return () -> cancelled.set(n, true);
        }, new Conversation.Timer() {
            @Override public long now() { return 0; }
            @Override public void in(long ms, Runnable r) { later.add(r); }
            @Override public void cancel(Runnable r) { later.remove(r); }
        }, new AudioConversation.Settings() {
            @Override public String audioSystem(int mode) { return ""; }
            @Override public boolean autoSpeak() { return true; }
            @Override public long pauseMs() { return 1200; }
        }, new AudioConversation.Screen() {
            @Override public void onState() { }
            @Override public void onPartial(boolean persian, String text) { }
            @Override public void onTurn(Conversation.Turn t) { cards.add(t); }
            @Override public void onUpdate(Conversation.Turn t) { }
            @Override public void onRemove(Conversation.Turn t) { cards.remove(t); }
            @Override public void onMessage(String m) { messages.add(m); }
        });
    }

    @Test
    public void fiveMinutesWithoutABreakLoseNothing() {
        c.start(Conversation.AUTO);
        quiet(1000);
        for (int i = 0; i < 30; i++) {               // ten seconds of speech, a breath, …
            talk(9700);
            quiet(300);
            assertTrue("not interrupted", said.isEmpty());
        }
        quiet(1500);
        assertEquals("one card", 1, cards.size());
        assertEquals("read once, when it is over", 1, said.size());
        long bytes = 0;
        for (byte[] h : heard) {
            bytes += h.length;
            assertTrue("parts stay short", h.length <= 22 * 32000);
        }
        assertTrue("all of it was heard: " + bytes / 32000.0, bytes / 32000.0 > 298);
        assertTrue(contexts.get(5).contains("s5"));      // each part knows the one before
        assertTrue(said.get(0).startsWith("t1 t2 t3"));
    }

    @Test
    public void speechWithoutAnyPauseIsCutAndKept() {
        c.start(Conversation.AUTO);
        quiet(500);
        talk(60000);
        quiet(1500);
        long bytes = 0;
        for (byte[] h : heard) bytes += h.length;
        assertTrue(heard.size() >= 3);
        assertTrue("" + bytes / 32000.0, bytes / 32000.0 >= 60);
        assertEquals(1, said.size());
    }

    @Test
    public void aBreathInAShortSentenceMakesOneSentence() {
        answering = false;
        c.start(Conversation.AUTO);
        quiet(500);
        talk(1500);
        quiet(700);
        assertEquals("translation starts early", 1, heard.size());
        calls.get(0).onProgress("<lang>fa</lang><src>من</src><t>저");
        talk(1500);
        quiet(1500);
        assertTrue(cancelled.get(0));
        assertEquals(2, heard.size());
        assertTrue(heard.get(1).length > heard.get(0).length + 32000);
        calls.get(1).onDone(answer("fa", "من فردا می‌آیم", "내일 가겠습니다"));
        calls.get(0).onDone(answer("fa", "old", "old"));
        assertEquals(1, cards.size());
        assertEquals("내일 가겠습니다", cards.get(0).translation);
        assertEquals("[내일 가겠습니다]", said.toString());
    }

    @Test
    public void eitherLanguageAtAnyTime() {
        answering = false;
        c.start(Conversation.AUTO);
        String[] langs = {"fa", "fa", "ko", "ko", "fa"};
        for (int i = 0; i < langs.length; i++) {
            quiet(400);
            talk(2000);
            quiet(1400);
            calls.get(i).onDone(answer(langs[i], "a" + i, "b" + i));
            assertEquals("b" + i, said.get(i));
            assertEquals(langs[i].equals("fa"), cards.get(i).persian);
            finishSpeaking();
        }
        assertTrue(contexts.get(4).contains("Korean speaker: a3"));
    }

    @Test
    public void backgroundNoiseIsNotSpeech() {
        noise = 900;
        c.start(Conversation.AUTO);
        quiet(20000);
        assertEquals(0, heard.size());
        sound(3000, 12000);
        quiet(1500);
        assertEquals(1, heard.size());
        sound(60, 20000);                            // a knock
        quiet(3000);
        assertEquals(1, heard.size());
    }

    @Test
    public void nothingSaidLeavesNoCard() {
        answering = false;
        c.start(Conversation.AUTO);
        quiet(500);
        talk(900);
        quiet(1500);
        calls.get(0).onDone("<lang>none</lang>");
        assertEquals(0, cards.size());
        assertEquals(0, said.size());
        assertTrue(c.listening());
    }

    @Test
    public void aFailedPartIsNotReadHalfAndCanBeRetried() {
        answering = false;
        c.start(Conversation.AUTO);
        quiet(500);
        talk(9500);
        quiet(300);
        talk(3000);
        quiet(1500);
        calls.get(0).onDone(answer("ko", "가", "الف"));
        calls.get(1).onError("x");
        assertTrue(cards.get(0).failed);
        assertEquals(0, said.size());
        c.retry(cards.get(0));
        calls.get(2).onDone(answer("ko", "나", "ب"));
        assertFalse(cards.get(0).failed);
        assertEquals("الف ب", cards.get(0).translation);
    }

    @Test
    public void oneSpeechPerTapAndStopIsSilent() {
        c.start(Conversation.FROM_KO);
        quiet(400);
        talk(1500);
        c.finish();
        assertFalse(c.running());
        assertEquals(1, heard.size());
        c.start(Conversation.AUTO);
        quiet(400);
        talk(1500);
        int before = said.size();
        c.stop();
        assertEquals(before, said.size());
    }
}
