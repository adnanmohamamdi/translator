package com.pol.translator;

/** A conversation the screens can drive, whichever way it hears and translates. */
interface Talk {
    void start(int mode);
    void stop();
    void finish();
    void flip();
    boolean replay(String text, boolean korean);
    void retry(Conversation.Turn t);
    void forget();
    boolean running();
    int mode();
    boolean listening();
    boolean speaking();
    boolean translating();
    boolean expectPersian();
}
