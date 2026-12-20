package pointandlearn;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

// the words the voice helper listens for + turning what it heard into a command
//
// the helper runs 2 grammars at once:
//   "commands"  = only our words, picked up well but would also match words inside sentences
//   "dictation" = anything people say, so "lets start the movie" comes back as the whole sentence
// so: commands results count if confident enough, dictation results only if the WHOLE thing
// someone said is a command word ("and" alone = "end", windows hears a lone "end" as "and" a lot)
// 12/20: no more "save" or numbers, the app just reads out what you point at. fewer words = heard better
public final class VoiceCommands {

    public enum Action { START, END, REPEAT, CANCEL, HELP }

    public record Command(Action action) {
    }

    public static final double MIN_CONFIDENCE = 0.6;
    public static final double MIN_DICTATION_CONFIDENCE = 0.4;

    private static final Map<String, Action> WORDS = new LinkedHashMap<>();
    // what dictation turns a short command into when its said alone
    private static final Map<String, String> SOUNDS_LIKE = new LinkedHashMap<>();

    static {
        WORDS.put("start", Action.START);
        WORDS.put("end", Action.END);
        WORDS.put("done", Action.END);
        WORDS.put("finish", Action.END);
        WORDS.put("repeat", Action.REPEAT);
        WORDS.put("cancel", Action.CANCEL);
        WORDS.put("help", Action.HELP);

        SOUNDS_LIKE.put("and", "end");
        SOUNDS_LIKE.put("an", "end");
        SOUNDS_LIKE.put("n", "end");
    }

    private VoiceCommands() {
    }

    // comma list for the helper's grammar
    public static String vocabulary() {
        List<String> all = new ArrayList<>(WORDS.keySet());
        return String.join(",", all);
    }

    // null = not a command (or not sure enough)
    public static Command parse(String text, double confidence, String grammar) {
        String said = normalize(text);
        if (said.isEmpty()) {
            return null;
        }
        if ("commands".equals(grammar)) {
            return confidence >= MIN_CONFIDENCE ? toCommand(said) : null;
        }
        if (confidence < MIN_DICTATION_CONFIDENCE) {
            return null;
        }
        return toCommand(SOUNDS_LIKE.getOrDefault(said, said));
    }

    static String normalize(String text) {
        if (text == null) {
            return "";
        }
        return text.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9 ]", " ").replaceAll("\\s+", " ").trim();
    }

    private static Command toCommand(String word) {
        Action action = WORDS.get(word);
        return action == null ? null : new Command(action); // null = sentence or some other word
    }
}
