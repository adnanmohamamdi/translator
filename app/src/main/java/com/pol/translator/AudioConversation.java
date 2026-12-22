package com.pol.translator;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * A conversation in which the model hears the voices themselves: the microphone stays open, either language
 * may be spoken at any time, and long speech is translated in parts while it goes on. Nothing is read aloud
 * until the speaker has finished. Pure Java, one thread.
 */
final class AudioConversation implements Talk, Segmenter.Listener {

    interface Mic {
        void open();                                 // frames go to feed()
        void close();
    }

    interface Interpreter {
        Runnable listen(byte[] pcm, String system, String context, Callback cb);      // returns "cancel"

        interface Callback {
            void onProgress(String answer);
            void onDone(String answer);
            void onError(String message);
        }
    }

    interface Settings {
        String audioSystem(int mode);
        boolean autoSpeak();
        long pauseMs();
    }

    interface Screen extends Conversation.Screen {
        void onRemove(Conversation.Turn t);
    }

    private static final int IDLE_FRAMES = 5 * 60 * 1000 / Segmenter.MS;

    private static final class Part {
        final int id;
        byte[] pcm;
        String source = "", translation = "", english = "", error = "";
        boolean done, failed;
        Conversation.Turn turn;
        Runnable cancel;
        int request;

        Part(int id, byte[] pcm) {
            this.id = id;
            this.pcm = pcm;
        }
    }

    private static final class Speech {
        final List<Part> parts = new ArrayList<>();
        Conversation.Turn spare;                     // card of a part that is coming again, longer
        int mode;

        boolean done() {
            for (Part p : parts) if (!p.done && !p.failed) return false;
            return true;
        }
    }

    private final Mic mic;
    private final Conversation.Voice voice;
    private final Interpreter interpreter;
    private final Conversation.Timer timer;
    private final Settings settings;
    private final Screen ui;

    private final ArrayDeque<String> history = new ArrayDeque<>();
    private final ArrayDeque<Speech> queue = new ArrayDeque<>();
    private final ArrayDeque<Conversation.Turn> toSay = new ArrayDeque<>();
    private Segmenter ears;
    private Speech speech;
    private boolean running, speaking, voiceNow, lastPersian = true;
    private int mode, quiet, saying;
    private final Runnable next = this::pump;

    AudioConversation(Mic mic, Conversation.Voice voice, Interpreter interpreter, Conversation.Timer timer,
                      Settings settings, Screen ui) {
        this.mic = mic;
        this.voice = voice;
        this.interpreter = interpreter;
        this.timer = timer;
        this.settings = settings;
        this.ui = ui;
    }

    @Override public boolean running() { return running; }
    @Override public int mode() { return mode; }
    @Override public boolean listening() { return running && !speaking; }
    @Override public boolean speaking() { return speaking; }
    @Override public boolean translating() { return !queue.isEmpty(); }
    @Override public boolean expectPersian() { return mode == Conversation.AUTO ? lastPersian : mode == Conversation.FROM_FA; }
    @Override public void flip() { }
    boolean hearing() { return running && voiceNow; }

    // ---------------------------------------------------------------- control

    @Override
    public void start(int newMode) {
        halt();
        mode = newMode;
        running = true;
        quiet = 0;
        ears = new Segmenter(settings.pauseMs(), this);
        mic.open();
        ui.onState();
    }

    @Override
    public void stop() {
        halt();
        ui.onState();
    }

    /** Silent at once; what was already said is still translated on screen. */
    private void halt() {
        if (running) mic.close();
        running = false;
        timer.cancel(next);
        hush();
        toSay.clear();
        queue.clear();
        if (ears != null) ears.finish();
        ears = null;
        voiceNow = false;
        speech = null;
    }

    @Override
    public void finish() {
        if (running && ears != null) ears.finish();
        if (running && mode != Conversation.AUTO) stop();
        ui.onState();
    }

    @Override
    public void forget() {
        stop();
        history.clear();
    }

    @Override
    public boolean replay(String text, boolean korean) {
        if (text.isEmpty()) return false;
        toSay.clear();
        boolean ok = say(text, korean);
        ui.onState();
        return ok;
    }

    @Override
    public void retry(Conversation.Turn t) {
        if (!(t.data instanceof List)) return;
        for (Object o : (List<?>) t.data) if (((Part) o).failed) send((Part) o, null, t.persian ? Conversation.FROM_FA : Conversation.FROM_KO);
        show(t);
    }

    // ---------------------------------------------------------------- hearing

    void feed(byte[] frame) {
        if (!running || speaking || ears == null) return;
        ears.feed(frame);
        if (ears == null) return;
        if (ears.talking()) quiet = 0;
        else if (++quiet > IDLE_FRAMES) {
            stop();
            ui.onMessage("چند دقیقه کسی حرف نزد؛ گوش‌دادن متوقف شد.");
        }
    }

    float level() {
        return running && !speaking && ears != null ? ears.level() : 0;
    }

    @Override
    public void onVoice() {
        voiceNow = true;
        ui.onState();
    }

    @Override
    public void onPart(int id, byte[] pcm) {
        voiceNow = false;
        if (speech == null) {
            speech = new Speech();
            speech.mode = mode;
        }
        Part p = new Part(id, pcm);
        speech.parts.add(p);
        send(p, speech, mode);
        ui.onState();
    }

    @Override
    public void onDrop(int id) {
        if (speech == null) return;
        for (int i = 0; i < speech.parts.size(); i++) {
            Part p = speech.parts.get(i);
            if (p.id != id) continue;
            p.request++;
            if (p.cancel != null) p.cancel.run();
            speech.parts.remove(i);
            if (p.turn != null) {
                parts(p.turn).remove(p);
                if (parts(p.turn).isEmpty()) speech.spare = p.turn;
                else show(p.turn);
            }
            return;
        }
    }

    @Override
    public void onSpeechOver() {
        voiceNow = false;
        Speech s = speech;
        speech = null;
        if (s == null || !running) return;
        queue.add(s);
        if (mode != Conversation.AUTO && running) {
            running = false;                         // one speech per tap
            mic.close();
            ears = null;
        }
        pump();
        ui.onState();
    }

    // ---------------------------------------------------------------- translating

    @SuppressWarnings("unchecked")
    private static List<Part> parts(Conversation.Turn t) {
        return (List<Part>) t.data;
    }

    private String context(Speech s, Part before) {
        StringBuilder b = new StringBuilder();
        for (String h : history) b.append(h).append('\n');
        if (s != null) {
            for (Part p : s.parts) {
                if (p == before) break;
                if (p.done && !p.source.isEmpty()) {
                    b.append("Same speech, just before this recording: ").append(p.source).append("  →  ")
                            .append(p.translation).append('\n');
                }
            }
        }
        return b.toString();
    }

    private void send(Part p, Speech s, int sendMode) {
        p.done = p.failed = false;
        p.error = "";
        final int id = ++p.request;
        p.cancel = interpreter.listen(p.pcm, settings.audioSystem(sendMode), context(s, p), new Interpreter.Callback() {
            @Override
            public void onProgress(String a) {
                if (id == p.request) take(p, s, a, false);
            }

            @Override
            public void onDone(String a) {
                if (id != p.request) return;
                take(p, s, a, true);
                p.done = true;
                p.pcm = null;
                if (p.turn != null) show(p.turn);
                pump();
            }

            @Override
            public void onError(String m) {
                if (id != p.request) return;
                p.failed = true;
                p.error = m;
                if (p.turn == null) attach(p, s, sendMode == Conversation.AUTO ? lastPersian : sendMode == Conversation.FROM_FA);
                show(p.turn);
                pump();
            }
        });
    }

    private void take(Part p, Speech s, String a, boolean complete) {
        String lang = Reply.done(a, "lang");
        if (lang == null) return;
        boolean fa = lang.toLowerCase(java.util.Locale.ROOT).startsWith("fa"), ko = lang.toLowerCase(java.util.Locale.ROOT).startsWith("ko");
        if (!fa && !ko) return;                      // no speech
        p.source = Reply.soFar(a, "src");
        p.translation = Reply.soFar(a, "t");
        p.english = Reply.soFar(a, "en");
        if (p.source.isEmpty() && p.translation.isEmpty()) return;
        if (p.turn == null) attach(p, s, fa);
        show(p.turn);
    }

    /** Puts a part on the card of its neighbour in the same language, or on a new one. */
    private void attach(Part p, Speech s, boolean persian) {
        lastPersian = persian;
        Conversation.Turn t = null;
        if (s != null) {
            int at = s.parts.indexOf(p);
            for (int i = at - 1; i >= 0 && t == null; i--) if (s.parts.get(i).turn != null) t = s.parts.get(i).turn;
            if (t != null && t.persian != persian) t = null;
            for (int i = at + 1; i < s.parts.size() && t == null; i++) {
                Conversation.Turn n = s.parts.get(i).turn;
                if (n != null) {
                    if (n.persian == persian) t = n;
                    break;
                }
            }
            if (s.spare != null) {
                if (t == null && s.spare.persian == persian) t = s.spare;
                else if (t != s.spare) ui.onRemove(s.spare);
                s.spare = null;
            }
        }
        boolean fresh = t == null;
        if (fresh) {
            t = new Conversation.Turn(persian);
            t.data = new ArrayList<Part>();
        }
        p.turn = t;
        List<Part> all = parts(t);
        int at = 0;
        while (at < all.size() && all.get(at).id < p.id) at++;
        all.add(at, p);
        if (fresh) ui.onTurn(t);
    }

    private void show(Conversation.Turn t) {
        StringBuilder src = new StringBuilder(), dst = new StringBuilder(), en = new StringBuilder();
        t.ready = true;
        t.failed = false;
        t.error = "";
        for (Part p : parts(t)) {
            join(src, p.source);
            join(dst, p.translation);
            join(en, p.english);
            if (!p.done) t.ready = false;
            if (p.failed) {
                t.failed = true;
                t.error = p.error;
            }
        }
        t.source = src.toString();
        t.translation = dst.toString();
        t.english = en.toString();
        ui.onUpdate(t);
    }

    private static void join(StringBuilder b, String s) {
        if (s.isEmpty()) return;
        if (b.length() > 0) b.append(' ');
        b.append(s);
    }

    // ---------------------------------------------------------------- reading aloud

    private void pump() {
        timer.cancel(next);
        if (speaking || voiceNow) return;            // never talk over someone
        while (true) {
            while (!toSay.isEmpty()) {
                Conversation.Turn t = toSay.poll();
                if (say(t.translation, t.persian)) {
                    ui.onState();
                    return;
                }
            }
            Speech s = queue.peek();
            if (s == null || !s.done()) {
                ui.onState();
                return;
            }
            queue.poll();
            if (s.spare != null) ui.onRemove(s.spare);
            List<Conversation.Turn> turns = new ArrayList<>();
            for (Part p : s.parts) if (p.turn != null && !turns.contains(p.turn)) turns.add(p.turn);
            if (turns.isEmpty() && s.mode != Conversation.AUTO) ui.onMessage("چیزی شنیده نشد؛ دوباره دکمه را بزنید.");
            for (Conversation.Turn t : turns) {
                if (t.failed) continue;              // half a translation would mislead
                history.add((t.persian ? "Persian speaker: " : "Korean speaker: ") + brief(t.source) + "  →  " + brief(t.translation));
                while (history.size() > 10) history.removeFirst();
                if (settings.autoSpeak() && !t.translation.isEmpty()) toSay.add(t);
            }
        }
    }

    private static String brief(String s) {
        return s.length() <= 220 ? s : s.substring(0, 110) + " … " + s.substring(s.length() - 110);
    }

    private boolean say(String text, boolean korean) {
        hush();
        final int id = ++saying;
        if (ears != null) ears.reset();              // the microphone is deaf while the phone speaks
        speech = speech != null && !speech.parts.isEmpty() ? keep(speech) : null;
        speaking = voice.say(text, korean, () -> {
            if (id != saying || !speaking) return;
            timer.in(200, () -> {                    // let the loudspeaker fade
                if (id != saying) return;
                speaking = false;
                quiet = 0;
                pump();
                ui.onState();
            });
        });
        return speaking;
    }

    /** Something was half said when a replay was tapped: it still gets its translation. */
    private Speech keep(Speech s) {
        queue.add(s);
        return null;
    }

    private void hush() {
        saying++;
        if (speaking) voice.stop();
        speaking = false;
    }
}
