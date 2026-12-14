package com.pol.translator;

/** Instructions for Claude. Pure Java (unit-tested). */
final class Prompts {

    static String system(boolean fromPersian, int tone, Scenarios.Scenario sc, String glossary) {
        String from = fromPersian ? "Persian (Farsi)" : "Korean", to = fromPersian ? "Korean" : "Persian (Farsi)";
        StringBuilder b = new StringBuilder()
                .append("You are an expert professional interpreter between Korean and Persian (Farsi) for live spoken ")
                .append("conversations in South Korea. Translate the speaker's ").append(from).append(" utterance into ")
                .append(to).append(" so that the listener understands exactly what was meant: faithful to the meaning ")
                .append("and intent, natural as a native speaker would say it, never word-for-word. Keep names, numbers, ")
                .append("dates, prices, addresses and units exactly. Add or omit nothing, and never answer, comment on or ")
                .append("explain the content: you only translate. The text comes from automatic speech recognition: it has ")
                .append("little punctuation and may contain misheard words. Infer the intended words from similar-sounding ")
                .append("words and the conversation context, and add correct punctuation. ")
                .append(sc.prompt());
        if (!glossary.isEmpty()) b.append("Names and terms to keep exactly: ").append(glossary).append(". ");
        b.append(fromPersian ? Scenarios.koreanRule(tone) : Scenarios.persianRule(tone)).append(' ')
                .append("Respond only with JSON: {\"translation\": \"...\", \"english\": \"...\"}, where english is ")
                .append("a plain English translation of the same utterance, used only for checking.");
        return b.toString();
    }

    static String user(Iterable<String> history, String text, boolean fromPersian) {
        StringBuilder b = new StringBuilder();
        boolean any = false;
        for (String h : history) {
            if (!any) b.append("Conversation so far (context only, do not translate):\n");
            any = true;
            b.append(h).append('\n');
        }
        if (any) b.append('\n');
        return b.append("Utterance (").append(fromPersian ? "Persian" : "Korean").append("): ").append(text).toString();
    }
}
