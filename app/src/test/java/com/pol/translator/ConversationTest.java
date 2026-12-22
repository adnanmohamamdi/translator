package com.pol.translator;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.Before;
import org.junit.Test;

/** Plays whole conversations with a simulated phone and clock. */
public class ConversationTest {

    private static final class Job {
        final long at;
        final Runnable r;
        Job(long at, Runnable r) { this.at = at; this.r = r; }
    }

    private long now;
    private final List<Job> jobs = new ArrayList<>();
    private final List<String> log = new ArrayList<>();            // what the phone did
    private final List<Conversation.Translator.Callback> calls = new ArrayList<>();
    private final List<String> asked = new ArrayList<>();
    private final List<String> messages = new ArrayList<>();
    private Runnable spoken;
    private boolean earsOpen, persianVoice = true;
    private Conversation c;
    private Conversation.Turn last;

    private void pass(long ms) {
        long end = now + ms;
        while (true) {
            Job first = null;
            for (Job j : jobs) if (j.at <= end && (first == null || j.at < first.at)) first = j;
            if (first == null) break;
            jobs.remove(first);
            now = first.at;
            first.r.run();
        }
        now = end;
    }

    private void hear(String... options) {
        assertTrue("microphone is open", earsOpen);
        earsOpen = false;
        c.onHeard(Arrays.asList(options));
    }

    private void nothing(boolean speech) {
        assertTrue("microphone is open", earsOpen);
        earsOpen = false;
        c.onNothing(speech);
    }

    private Conversation.Translator.Callback call() {
        return calls.get(calls.size() - 1);
    }

    private String did() {
        return log.get(log.size() - 1);
    }

    private void finishSpeaking() {
        spoken.run();
        pass(300);
    }

    @Before
    public void setUp() {
        c = new Conversation(new Conversation.Ears() {
            @Override public void listen(boolean persian) {
                assertFalse("only one microphone session at a time", earsOpen);
                earsOpen = true;
                log.add(persian ? "listen fa" : "listen ko");
            }
            @Override public void finish() { log.add("finish"); }
            @Override public void cancel() { earsOpen = false; }
        }, new Conversation.Voice() {
            @Override public boolean say(String text, boolean korean, Runnable done) {
                assertFalse("never speaks with an open microphone", earsOpen);
                if (!korean && !persianVoice) return false;
                spoken = done;
                log.add("say " + text);
                return true;
            }
            @Override public void stop() { log.add("hush"); }
        }, (fromPersian, text, system, user, cb) -> {
            asked.add(user);
            calls.add(cb);
            return () -> { };
        }, new Conversation.Timer() {
            @Override public long now() { return now; }
            @Override public void in(long ms, Runnable r) { jobs.add(new Job(now + ms, r)); }
            @Override public void cancel(Runnable r) { jobs.removeIf(j -> j.r == r); }
        }, new Conversation.Settings() {
            @Override public String system(boolean fromPersian) { return ""; }
            @Override public boolean autoSpeak() { return true; }
            @Override public long pauseMs() { return 900; }
        }, new Conversation.Screen() {
            @Override public void onState() { }
            @Override public void onPartial(boolean persian, String text) { }
            @Override public void onTurn(Conversation.Turn t) { last = t; }
            @Override public void onUpdate(Conversation.Turn t) { }
            @Override public void onMessage(String m) { messages.add(m); }
        });
    }

    @Test
    public void twoPeopleTalkHandsFree() {
        c.start(Conversation.AUTO);
        assertEquals("listen fa", did());
        hear("سلام");
        call().onTranslation(Reply.OK, "안녕하십니까");
        assertEquals("not read before the pause is over", "listen fa", did());
        pass(900);
        assertEquals("say 안녕하십니까", did());
        finishSpeaking();
        assertEquals("listen ko", did());
        hear("네 반갑습니다");
        pass(900);
        call().onTranslation(Reply.OK, "خوشوقتم");
        assertEquals("say خوشوقتم", did());
        finishSpeaking();
        assertEquals("listen fa", did());
        assertTrue(asked.get(asked.size() - 1).contains("안녕하십니까"));     // context is passed on
    }

    @Test
    public void aSpeakerWhoGoesOnIsNotCutOff() {
        c.start(Conversation.AUTO);
        hear("من فردا");
        call().onTranslation(Reply.OK, "내일 저는");
        pass(500);
        c.onSpeechStart();
        pass(5000);
        assertEquals("listen fa", did());
        hear("به دانشگاه می‌آیم");
        pass(900);
        assertEquals("the early translation is not used", "listen fa", log.get(log.size() - 1));
        call().onTranslation(Reply.OK, "내일 대학교에 가겠습니다");
        assertEquals("say 내일 대학교에 가겠습니다", did());
        assertEquals("من فردا به دانشگاه می‌آیم", last.source);
    }

    @Test
    public void theTranslationStartsBeforeTheFinalTextAndSilenceCountsOnce() {
        c.start(Conversation.AUTO);
        c.onPartial("سلام خوبی");
        pass(600);
        c.onSpeechEnd();
        assertEquals(1, calls.size());
        call().onTranslation(Reply.OK, "안녕하십니까");
        pass(200);
        hear("سلام خوبی؟", "سلام خوبین");
        assertEquals("not asked again", 1, calls.size());
        pass(200);
        assertEquals("about 900 ms of silence in all", "say 안녕하십니까", log.get(log.size() - 1));
    }

    @Test
    public void aLongSpeechIsTranslatedInPartsAndReadWhenItIsOver() {
        String part = new String(new char[210]).replace('\0', 'س');
        c.start(Conversation.AUTO);
        for (int i = 0; i < 5; i++) {
            hear(part + i);
            call().onTranslation(Reply.OK, "말" + i);
            pass(300);
            c.onSpeechStart();
            pass(4000);
            assertFalse("not interrupted", log.toString().contains("say"));
            assertEquals("listen fa", did());
        }
        assertEquals("each part once", 5, calls.size());
        nothing(true);
        for (int i = 0; i < 5; i++) {
            assertEquals("say 말" + i, did());
            finishSpeaking();
        }
        assertEquals("listen ko", did());
    }

    @Test
    public void hundredsOfTurnsStaySmall() {
        c.start(Conversation.AUTO);
        for (int i = 0; i < 300; i++) {
            boolean fa = i % 2 == 0;
            hear(fa ? "سلام " + i : "안녕 " + i);
            call().onTranslation(Reply.OK, fa ? "안녕" : "سلام");
            pass(900);
            assertTrue(did().startsWith("say"));
            finishSpeaking();
            assertEquals(fa ? "listen ko" : "listen fa", did());
        }
        assertTrue(asked.get(299).split("\n").length < 14);
    }

    @Test
    public void aDifferentFinalTextIsTranslatedAgain() {
        c.start(Conversation.AUTO);
        c.onPartial("من فردا");
        c.onSpeechEnd();
        Conversation.Translator.Callback old = call();
        hear("من فردا نمی‌آیم");
        old.onTranslation(Reply.OK, "x");
        assertEquals("من فردا نمی‌آیم", last.source);
        assertEquals(2, calls.size());
        call().onTranslation(Reply.OK, "내일 못 갑니다");
        pass(900);
        assertEquals("say 내일 못 갑니다", did());
    }

    @Test
    public void noiseAfterASentenceStillEndsTheTurn() {
        c.start(Conversation.AUTO);
        hear("سلام");
        call().onTranslation(Reply.OK, "안녕하십니까");
        pass(300);
        c.onSpeechStart();                       // a door slams
        pass(3000);
        nothing(true);
        assertEquals("say 안녕하십니까", did());
    }

    @Test
    public void aQuickEmptyResultDoesNotStopListening() {
        c.start(Conversation.AUTO);
        nothing(false);
        pass(200);
        assertTrue(earsOpen);
        c.flip();
        nothing(false);                          // right after a cancel
        pass(200);
        assertTrue(earsOpen);
    }

    @Test
    public void noiseNeverChangesWhoseTurnItIs() {
        c.start(Conversation.AUTO);
        for (int i = 0; i < 5; i++) {
            nothing(true);
            pass(200);
            assertEquals("listen fa", did());
        }
        c.turnTo(false);
        assertEquals("listen ko", did());
        assertTrue(earsOpen);
        hear("안녕하세요");
        pass(900);
        call().onTranslation(Reply.OK, "سلام");
        c.turnTo(false);                         // the same person again, without waiting for the voice
        assertEquals("listen ko", did());
    }

    @Test
    public void wrongLanguageIsNotReadAloudAndTheOtherIsHeardNext() {
        c.start(Conversation.AUTO);
        hear("انیونگ هاسه یو");
        pass(900);
        call().onTranslation(Reply.WRONG, "");
        assertEquals("listen ko", did());
        assertFalse(log.toString().contains("say"));
    }

    @Test
    public void aRoughOfflineTranslationIsNotReadAloud() {
        c.start(Conversation.AUTO);
        hear("سلام");
        pass(900);
        call().onTranslation(Reply.ROUGH, "안녕");
        assertEquals("listen ko", did());
        assertFalse(log.toString().contains("say"));
    }

    @Test
    public void withoutAPersianVoiceTheConversationGoesOn() {
        persianVoice = false;
        c.start(Conversation.AUTO);
        c.flip();
        hear("안녕하세요");
        pass(900);
        call().onTranslation(Reply.OK, "سلام");
        assertEquals("listen fa", did());
    }

    @Test
    public void aFailedTranslationDoesNotBlockAndCanBeRetried() {
        c.start(Conversation.AUTO);
        hear("سلام");
        pass(900);
        call().onError("x");
        assertEquals("the same person tries again", "listen fa", did());
        assertTrue(last.failed);
        c.retry(last);
        call().onTranslation(Reply.OK, "안녕하십니까");
        assertEquals("안녕하십니까", last.translation);
        assertFalse(last.failed);
    }

    @Test
    public void oneSentencePerTap() {
        c.start(Conversation.FROM_KO);
        assertEquals("listen ko", did());
        c.finish();
        hear("감사합니다", "감사합니당");
        assertFalse(c.running());
        assertTrue(asked.get(0).contains("감사합니당"));
        call().onTranslation(Reply.OK, "سپاسگزارم");
        assertEquals("say سپاسگزارم", did());
        finishSpeaking();
        assertFalse(earsOpen);
    }

    @Test
    public void tappingDoneWithoutSpeakingStops() {
        c.start(Conversation.FROM_FA);
        c.finish();
        nothing(false);
        pass(1000);
        assertFalse(earsOpen);
        assertFalse(c.running());
        assertEquals(1, messages.size());
    }

    @Test
    public void switchingIsImmediateAndNothingOldIsReadAloud() {
        c.start(Conversation.FROM_FA);
        hear("سلام");
        c.start(Conversation.FROM_KO);
        assertEquals("listen ko", did());
        call().onTranslation(Reply.OK, "안녕하십니까");
        pass(2000);
        assertEquals("listen ko", did());
        assertEquals("안녕하십니까", last.translation);
    }

    @Test
    public void stopIsSilent() {
        c.start(Conversation.AUTO);
        hear("سلام");
        pass(900);
        c.stop();
        call().onTranslation(Reply.OK, "안녕하십니까");
        pass(5000);
        assertFalse(earsOpen);
        assertFalse(log.toString().contains("say"));
    }

    @Test
    public void replayPausesListening() {
        c.start(Conversation.AUTO);
        assertTrue(c.replay("안녕하십니까", true));
        assertFalse(earsOpen);
        finishSpeaking();
        assertTrue(earsOpen);
    }

    @Test
    public void silenceForMinutesTurnsTheMicrophoneOff() {
        c.start(Conversation.AUTO);
        for (int i = 0; i < 40; i++) {
            nothing(false);
            pass(200);
        }
        assertFalse(c.running());
    }
}
