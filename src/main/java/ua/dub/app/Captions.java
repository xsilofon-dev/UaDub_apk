package ua.dub.app;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Перетворює субтитри YouTube на цілі речення з часом початку. */
final class Captions {
    static class Line {
        double start;
        String text;
        Line(double s, String t) { start = s; text = t; }
    }

    private static final Pattern TEXT = Pattern.compile(
            "<text start=\"([0-9.]+)\"(?: dur=\"([0-9.]+)\")?[^>]*>(.*?)</text>", Pattern.DOTALL);

    static List<Line> parse(String xml) {
        List<Line> result = new ArrayList<>();
        StringBuilder sentence = new StringBuilder();
        double start = 0;
        Matcher m = TEXT.matcher(xml);
        while (m.find()) {
            double from = Double.parseDouble(m.group(1));
            double length = m.group(2) == null ? 0 : Double.parseDouble(m.group(2));
            String text = unescape(unescape(m.group(3))).replaceAll("<[^>]+>", "").trim();
            if (text.isEmpty()) continue;
            String[] words = text.split("\\s+");
            for (int i = 0; i < words.length; i++) {
                if (sentence.length() == 0) start = from + length * i / words.length;
                else sentence.append(' ');
                sentence.append(words[i]);
                boolean end = words[i].matches(".*[.?!][\"”»)]?");
                if ((end && sentence.length() >= 40) || sentence.length() > 220) {
                    result.add(new Line(start, sentence.toString()));
                    sentence.setLength(0);
                }
            }
        }
        if (sentence.length() > 0) result.add(new Line(start, sentence.toString()));
        return result;
    }

    private static String unescape(String s) {
        return s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
                .replace("&#39;", "'").replace("&amp;", "&");
    }

    private Captions() {}
}
