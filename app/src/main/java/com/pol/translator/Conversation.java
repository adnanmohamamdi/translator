package com.pol.translator;

import java.util.ArrayDeque;
import java.util.List;

/**
 * Whose turn it is, when a speaker has finished, and what is read aloud next.
 * Pure Java: the phone's ears, voice, clock and the translator are passed in, so it is unit-tested.
 * Every call and callback happens on one thread.
 */
final class Conversation implements Talk {

    static final int AUTO = 0, FROM_FA = 1, FROM_KO = 2;
    /** Long speech is translated in parts of about this many characters, read aloud when it is over. */
    private static final int PART = 200;
    private static final int MAX_SILENCES = 40;      // auto mode gives up after a few minutes of nothing

    /** Hears one person in one language; each listen() ends in exactly one onHeard/onNothing/onBroken. */
    interface Ears {
        void listen(boolean persian);
        void finish();                               // deliver what was heard so far
        void cancel();                               // forget it; no more callbacks
    }

    interface Voice {
        /** @return false if the phone has no voice for that language (done is then never called) */
        boolean say(String text, boolean korean, Runnable done);
        void stop();
    }

    interface Translator {
        /** @return "cancel" */
        Runnable translate(boolean fromPersian, String text, String system, String user, Callback cb);

        interface Callback {
            void onProgress(String translation);
            void onTranslation(int status, String translation);           // ready to be read aloud
            void onDetails(String english, String corrected);
            void onError(String message);
        }
    }

    interface Timer {
        long now();
        void in(long ms, Runnable r);
        void cancel(Runnable r);
    }

    interface Settings {
        String system(boolean fromPersian);
        boolean autoSpeak();
        long pauseMs();
    }

    interface Screen {
        void onState();
        void onPartial(boolean persian, String text);
        void onTurn(Turn t);
        void onUpdate(Turn t);
        void onMessage(String message);
    }

    static final class Turn {
        final boolean persian;                       // who spoke
        String source = "", alternatives = "", corrected = "", translation = "", english = "", error = "";
        int status = Reply.OK;
        boolean ready, failed;
        Object view, data;
        private boolean closed, remembered;
        private int request;
        private String requestedFor = "";
        private Runnable cancel;

        Turn(boolean persian) {
            this.persian = persian;
        }

        String shownSource() {
            return corrected.isEmpty() ? source : corrected;
        }
    }

    private final Ears ears;
    private final Voice voice;
    private final Translator translator;
    private final Timer timer;
    private final Settings settings;
    private final Screen ui;

    private final ArrayDeque<String> history = new ArrayDeque<>();
    private final ArrayDeque<Turn> queue = new ArrayDeque<>();     // finished, not yet read aloud
    private Turn turn;                                             // the speaker may still go on
    private int mode, silences, speech;
    private String lastPartial = "", beforeDraft;          // beforeDraft: the turn already shows unconfirmed words
    private long quietSince;
    private boolean goingOn, goingOnPersian;               // earlier parts of this speech are already in the queue
    private boolean running, listening, speaking, finishing, pausing, expectPersian = true, hearingPersian = true;

    private final Runnable endOfTurn = () -> {
        pausing = false;
        endSpeech();
    };
    private final Runnable relisten = this::listen;
    private final Runnable next = this::pump;

    Conversation(Ears ears, Voice voice, Translator translator, Timer timer, Settings settings, Screen ui) {
        this.ears = ears;
        this.voice = voice;
        this.translator = translator;
        this.timer = timer;
        this.settings = settings;
        this.ui = ui;
    }

    @Override public boolean running() { return running; }
    @Override public int mode() { return mode; }
    @Override public boolean listening() { return listening; }
    @Override public boolean speaking() { return speaking; }
    @Override public boolean translating() { return !queue.isEmpty(); }
    @Override public boolean expectPersian() { return turn != null ? turn.persian : goingOn ? goingOnPersian : expectPersian; }
    private boolean talking() { return turn != null || goingOn; }

    // ---------------------------------------------------------------- control

    @Override public void start(int newMode) {
        halt();
        mode = newMode;
        running = true;
        if (mode != AUTO) expectPersian = mode == FROM_FA;
        listen();
        ui.onState();
    }

    @Override public void stop() {
        halt();
        ui.onState();
    }

    /** Stops hearing and speaking at once. What was already said is still translated on screen. */
    private void halt() {
        running = finishing = false;
        silences = 0;
        timer.cancel(relisten);
        timer.cancel(next);
        stopPause();
        stopEars();
        hush();
        queue.clear();
        goingOn = false;
        if (turn != null) {
            Turn t = turn;
            turn = null;
            t.closed = true;
            translate(t);
            remember(t);
        }
    }

    /** The speaker tapped "done". */
    @Override public void finish() {
        if (!running) return;
        if (listening) {
            finishing = true;
            ears.finish();
        } else if (talking()) {
            endSpeech();
        } else {
            stop();
        }
        ui.onState();
    }

    /** Auto mode: the other person is going to speak. */
    @Override public void flip() {
        expectPersian = !expectPersian;
        if (running && !talking() && !speaking && queue.isEmpty()) {
            stopEars();
            listen();
        }
        ui.onState();
    }

    /** Auto mode: it is this person's turn now, whoever was expected. */
    void turnTo(boolean persian) {
        if (!running || mode != AUTO) return;
        if (talking() && expectPersian() != persian) endSpeech();
        if (speaking) {
            hush();
            timer.cancel(next);
        }
        expectPersian = persian;
        if (!talking() && queue.isEmpty() && !(listening && hearingPersian == persian)) {
            stopEars();
            listen();
        }
        ui.onState();
    }

    /** Reads something aloud on request; listening goes on afterwards. */
    @Override public boolean replay(String text, boolean korean) {
        if (text.isEmpty()) return false;
        boolean ok = say(text, korean);
        if (!ok) pump();
        ui.onState();
        return ok;
    }

    @Override public void retry(Turn t) {
        t.requestedFor = "";
        translate(t);
    }

    @Override public void forget() {
        stop();
        history.clear();
    }

    // ---------------------------------------------------------------- hearing

    private void listen() {
        timer.cancel(relisten);
        if (!running || listening || speaking || !talking() && !queue.isEmpty()) return;
        listening = true;
        lastPartial = "";
        beforeDraft = null;
        hearingPersian = expectPersian();
        ears.listen(hearingPersian);
        ui.onState();
    }

    private void stopEars() {
        if (listening) ears.cancel();
        listening = false;
    }

    private void stopPause() {
        timer.cancel(endOfTurn);
        pausing = false;
    }

    void onSpeechStart() {
        if (listening) stopPause();                    // they go on talking: don't cut them off
    }

    void onPartial(String text) {
        if (!listening || text.isEmpty()) return;
        stopPause();
        if (!text.equals(lastPartial)) quietSince = timer.now();
        lastPartial = text;
        if (beforeDraft != null) return;
        boolean p = language(text);
        ui.onPartial(p, turn != null && turn.persian == p ? turn.source + " " + text : text);
    }

    /**
     * The recognizer noticed silence; its final text follows up to a second later and is nearly always
     * the same, so the translation starts now.
     */
    void onSpeechEnd() {
        if (!listening || lastPartial.isEmpty() || beforeDraft != null) return;
        boolean p = language(lastPartial);
        if (turn != null && turn.persian != p) return;
        beforeDraft = turn == null ? "" : turn.source;
        boolean first = turn == null;
        if (first) turn = new Turn(p);
        turn.source = (beforeDraft + " " + lastPartial).trim();
        if (first) ui.onTurn(turn);
        else ui.onUpdate(turn);
        translate(turn);
    }

    /** @param options what may have been said, most likely first */
    void onHeard(List<String> options) {
        if (!listening) return;
        listening = false;
        silences = 0;
        String text = options.get(0);
        boolean p = beforeDraft != null ? turn.persian : language(text);
        if (beforeDraft != null) turn.source = beforeDraft;
        beforeDraft = null;
        if (lastPartial.isEmpty()) quietSince = timer.now();
        if (turn != null && turn.persian != p) close(turn);
        if (turn == null) {
            turn = new Turn(p);
            add(turn, options);
            ui.onTurn(turn);
        } else {
            add(turn, options);
            ui.onUpdate(turn);
        }
        translate(turn);                               // usually ready by the time the pause is over
        if (finishing || !running) {
            close(turn);
            return;
        }
        if (turn.source.length() >= PART) {            // a long speech: this part is complete
            Turn part = turn;
            turn = null;
            goingOn = true;
            goingOnPersian = part.persian;
            part.closed = true;
            remember(part);
            queue.add(part);
        }
        pausing = true;
        timer.cancel(endOfTurn);
        timer.in(Math.max(200, settings.pauseMs() - (timer.now() - quietSince)), endOfTurn);   // silence so far counts
        listen();                                      // in case they go on
    }

    /** @param speech there was a voice, but no words were recognized */
    void onNothing(boolean speech) {
        if (!listening) return;
        listening = false;
        if (talking()) {
            if (pausing && !finishing) timer.in(100, relisten);
            else endSpeech();
            return;
        }
        if (finishing || mode != AUTO && ++silences >= 2) {
            stop();
            ui.onMessage("چیزی شنیده نشد؛ دوباره دکمه را بزنید.");
            return;
        }
        if (mode == AUTO) {
            if (++silences >= MAX_SILENCES) {
                stop();
                ui.onMessage("چند دقیقه کسی حرف نزد؛ گوش‌دادن متوقف شد.");
                return;
            }
        }
        timer.in(150, relisten);
        ui.onState();
    }

    void onBroken(String message) {
        if (!listening) return;
        listening = false;
        stop();
        ui.onMessage(message);
    }

    private boolean language(String text) {
        Boolean p = Script.isPersian(text);
        return p != null ? p : hearingPersian;
    }

    private static void add(Turn t, List<String> options) {
        t.source = (t.source + " " + options.get(0)).trim();
        if (options.size() > 1) {
            StringBuilder b = new StringBuilder(t.alternatives);
            for (int i = 0; i < options.size(); i++) b.append(i == 0 ? "- " : " | ").append(options.get(i));
            t.alternatives = b.append('\n').toString();
        }
    }

    // ---------------------------------------------------------------- finished turns

    private void endSpeech() {
        if (turn != null) {
            close(turn);
            return;
        }
        if (!goingOn) return;
        goingOn = finishing = false;
        stopPause();
        stopEars();
        if (mode == AUTO) expectPersian = !goingOnPersian;
        else running = false;
        pump();
        ui.onState();
    }

    private void close(Turn t) {
        stopPause();
        stopEars();
        if (t == turn) turn = null;
        finishing = goingOn = false;
        t.closed = true;
        if (mode == AUTO) expectPersian = !t.persian;
        else running = false;                          // one sentence per tap
        translate(t);
        remember(t);
        queue.add(t);
        pump();
        ui.onState();
    }

    private void translate(Turn t) {
        if (same(t.source, t.requestedFor)) return;
        if (t.cancel != null) t.cancel.run();
        t.requestedFor = t.source;
        t.ready = t.failed = false;
        t.corrected = t.english = t.error = "";
        final int id = ++t.request;
        t.cancel = translator.translate(t.persian, t.source, settings.system(t.persian),
                Prompts.user(history, t.source, t.alternatives, t.persian), new Translator.Callback() {
                    @Override
                    public void onProgress(String translation) {
                        if (id != t.request || t.ready) return;
                        t.translation = translation;
                        ui.onUpdate(t);
                    }

                    @Override
                    public void onTranslation(int status, String translation) {
                        if (id != t.request) return;
                        t.status = status;
                        t.translation = translation;
                        t.ready = true;
                        remember(t);
                        ui.onUpdate(t);
                        pump();
                    }

                    @Override
                    public void onDetails(String english, String corrected) {
                        if (id != t.request) return;
                        t.english = english;
                        t.corrected = corrected;
                        ui.onUpdate(t);
                    }

                    @Override
                    public void onError(String message) {
                        if (id != t.request) return;
                        t.failed = true;
                        t.error = message;
                        t.translation = "";
                        ui.onUpdate(t);
                        pump();
                    }
                });
    }

    private static String brief(String s) {
        return s.length() <= 160 ? s : s.substring(0, 160) + "…";
    }

    private static boolean same(String a, String b) {
        return a.replaceAll("[\\s\\p{Punct}؟،؛]+", "").equals(b.replaceAll("[\\s\\p{Punct}؟،؛]+", "")) && !b.isEmpty();
    }

    private void remember(Turn t) {
        if (!t.closed || !t.ready || t.remembered || t.status != Reply.OK) return;
        t.remembered = true;
        history.add((t.persian ? "Persian speaker: " : "Korean speaker: ") + brief(t.source) + "  →  " + brief(t.translation));
        while (history.size() > 8) history.removeFirst();
    }

    /** Reads finished turns aloud in order; when none are left, listens again. */
    private void pump() {
        timer.cancel(next);
        if (talking()) {                               // never talk over someone
            if (!speaking) listen();
            return;
        }
        while (!speaking) {
            Turn h = queue.peek();
            if (h == null) {
                if (running) listen();
                ui.onState();
                return;
            }
            if (!h.ready && !h.failed) return;         // its translation is on the way
            queue.poll();
            if (h.failed) {
                if (mode == AUTO && queue.isEmpty()) expectPersian = h.persian;      // the same person tries again
                continue;
            }
            if (h.status == Reply.ROUGH) continue;
            if (h.status != Reply.OK) {
                // Unclear: the same person repeats. Wrong language: it was the other person (already expected).
                if (mode == AUTO && queue.isEmpty()) expectPersian = (h.status == Reply.UNCLEAR) == h.persian;
                continue;
            }
            if (settings.autoSpeak()) say(h.translation, h.persian);
        }
        ui.onState();
    }

    private boolean say(String text, boolean korean) {
        stopEars();
        hush();
        final int id = ++speech;
        speaking = voice.say(text, korean, () -> {
            if (id != speech || !speaking) return;
            speaking = false;
            ui.onState();
            timer.in(200, next);                       // let the loudspeaker fade
        });
        return speaking;
    }

    private void hush() {
        speech++;
        if (speaking) voice.stop();
        speaking = false;
    }
}
