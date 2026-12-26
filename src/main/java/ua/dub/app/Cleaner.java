package ua.dub.app;

import java.util.regex.Pattern;

/** Прибирає запинки живої мови: "uh", "um" і слова або фрази, сказані двічі поспіль. */
final class Cleaner {
    private static final String WORD = "[\\p{L}'’]+";
    private static final int FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;

    private static final Pattern FILLER = Pattern.compile(
            "(?<![\\p{L}'’-])(?:uh|um|uhm|erm|mhm)(?![\\p{L}'’-])[,.]?\\s*", FLAGS);

    // Фраза з 1-4 слів, яка одразу повторюється. Крапка між ними не рахується повтором.
    private static final Pattern REPEAT = Pattern.compile(
            "(?<![\\p{L}'’-])((?:" + WORD + "[ ,]+){0,3}" + WORD + ")(?:[ ,]+\\1)+(?![\\p{L}'’-])", FLAGS);

    static String clean(String text, boolean english) {
        String s = text.replaceAll("\\s+", " ");
        if (english) s = FILLER.matcher(s).replaceAll("");
        String before;
        do {
            before = s;
            s = REPEAT.matcher(s).replaceAll("$1");
        } while (!s.equals(before));
        return s.trim();
    }

    private Cleaner() {}
}
