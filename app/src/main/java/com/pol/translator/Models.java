package com.pol.translator;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Picks the best Gemini models this key can use (newest stable Flash first). */
final class Models {
    private static final Pattern VERSION = Pattern.compile("gemini-(\\d+(?:\\.\\d+)?)");

    static List<String> rank(List<String> names, boolean tts) {
        List<String> out = new ArrayList<>();
        for (String n : names) {
            String l = n.toLowerCase();
            if (!l.startsWith("gemini") || !l.contains("flash") || l.contains("tts") != tts) continue;
            if (l.matches(".*(live|image|transcribe|embed|audio|omni|banana|robotics|computer|thinking|translate).*")) continue;
            out.add(n);
        }
        out.sort((a, b) -> Double.compare(score(b, tts), score(a, tts)));
        return out;
    }

    static double score(String name, boolean tts) {
        String n = name.toLowerCase();
        double v = 0;
        Matcher m = VERSION.matcher(n);
        if (m.find()) v = Double.parseDouble(m.group(1));
        double s = v * 10;
        if (n.contains("lite")) s -= tts ? 5 : 40;      // lite translates worse
        if (n.contains("preview") || n.contains("exp")) s -= 3;
        if (n.contains("latest")) s -= 1;
        return s;
    }
}
