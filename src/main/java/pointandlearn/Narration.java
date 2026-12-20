package pointandlearn;

import java.util.List;
import java.util.Locale;

// what the app says out loud. kept short, someone who cant see the screen has to sit thru all of it
public final class Narration {

    private Narration() {
    }

    public static String welcome(boolean listening) {
        if (listening) {
            return "Point and Learn is ready. Hold a page up to the camera and say start. "
                    + "Say help to hear all the commands.";
        }
        return "Point and Learn is ready. Voice commands are off, so press Select to read a word.";
    }

    public static String help() {
        return "Say start, wait for three, two, one, go, then point just under a word, or circle it. "
                + "Say end when you are done. "
                + "If I find more than one word, say the number of the one you want. "
                + "Say save to keep the word, repeat to hear it again, or cancel to stop. "
                + "A high beep means I can see your hand. A low beep means I lost it. "
                + "Wait until I finish talking before you say a command.";
    }

    // "I found 3 words. 1, big. 2, words. 3, hello. Say the number of the word you want."
    public static String choices(List<String> words) {
        int n = Math.min(words.size(), VoiceCommands.MAX_CHOICES);
        StringBuilder sb = new StringBuilder("I found ").append(words.size()).append(" words. ");
        for (int i = 0; i < n; i++) {
            sb.append(i + 1).append(", ").append(spoken(words.get(i))).append(". ");
        }
        return sb.append("Say the number of the word you want.").toString();
    }

    public static String definition(DictionaryClient.Definition d, boolean alreadySaved) {
        StringBuilder sb = new StringBuilder(spoken(d.word())).append(". ");
        if (!d.partOfSpeech().isEmpty()) {
            sb.append(d.partOfSpeech()).append(". ");
        }
        sb.append(endSentence(d.definition())).append(' ');
        if (!d.example().isEmpty()) {
            sb.append("For example: ").append(endSentence(d.example())).append(' ');
        }
        sb.append(alreadySaved ? "It is already in your notebook." : "Say save to keep it, or repeat to hear it again.");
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
