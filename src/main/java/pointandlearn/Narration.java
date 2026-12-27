package pointandlearn;

import java.util.List;
import java.util.Locale;

// what the app says out loud. kept short, someone who cant see the screen has to sit thru all of it
public final class Narration {

    private Narration() {
    }

    // most words read out in one go, a whole page would take minutes
    public static final int MAX_READ_WORDS = 80;

    public static String welcome(boolean listening) {
        if (listening) {
            return "Point and Learn is ready. Hold up a page, and press the space bar, or say start. "
                    + "After go, hold your finger under a word, or circle some text. I will read it out loud.";
        }
        return "Point and Learn is ready. Hold up a page, and press the space bar. "
                + "After go, hold your finger under a word, or circle some text. I will read it out loud.";
    }

    public static String help() {
        return "Press the space bar, or say start. Wait for three, two, one, go. "
                + "Hold your finger still just under a word to hear that word. "
                + "Or draw a circle around some text, and take your hand away, to hear all of it. "
                + "You can hold the page with your other hand. "
                + "It stops by itself. To stop it sooner, press the space bar again, or say end. "
                + "If I can't see your hand, I read everything the camera sees. "
                + "Press R or say repeat to hear it again. Press escape or say cancel to stop. "
                + "A high beep means I can see your hand. A low beep means I lost it.";
    }

    // the text they pointed at / circled, to read out
    public static String reading(List<String> words) {
        int n = Math.min(words.size(), MAX_READ_WORDS);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            sb.append(i == 0 ? "" : " ").append(spoken(words.get(i)));
        }
        if (words.size() > n) {
            sb.append(". And ").append(words.size() - n).append(" more words.");
        }
        return sb.toString();
    }

    // full: "big. adjective. Of great size. For example: a big house."
    public static String definition(DictionaryClient.Definition d) {
        return spoken(d.word()) + ". " + meaning(d);
    }

    // just the meaning, when the word was already read out
    public static String meaning(DictionaryClient.Definition d) {
        StringBuilder sb = new StringBuilder();
        if (!d.partOfSpeech().isEmpty()) {
            sb.append(d.partOfSpeech()).append(". ");
        }
        sb.append(endSentence(d.definition()));
        if (!d.example().isEmpty()) {
            sb.append(" For example: ").append(endSentence(d.example()));
        }
        return sb.toString();
    }

    // lower case so the voice doesnt spell out "WORDS" as letters
    static String spoken(String word) {
        return word.toLowerCase(Locale.ROOT);
    }

    private static String endSentence(String s) {
        String t = s.trim();
        if (t.isEmpty() || t.endsWith(".") || t.endsWith("!") || t.endsWith("?")) {
            return t;
        }
        return t + ".";
    }
}
