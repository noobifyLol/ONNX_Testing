package pointandlearn;

import java.time.LocalDate;

// 1 saved word. stored as word<tab>def<tab>date on 1 line
// tabs + newlines escaped so a def cant break the file
public record VocabEntry(String word, String definition, LocalDate date) {

    public String toLine() {
        return escape(word) + "\t" + escape(definition) + "\t" + date;
    }

    public static VocabEntry fromLine(String line) {
        String[] parts = line.split("\t", -1);
        if (parts.length != 3) {
            throw new IllegalArgumentException("Bad notebook line: " + line);
        }
        return new VocabEntry(unescape(parts[0]), unescape(parts[1]), LocalDate.parse(parts[2]));
    }

    static String escape(String s) {
        return s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "");
    }

    static String unescape(String s) {
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char next = s.charAt(++i);
                out.append(switch (next) {
                    case 't' -> '\t';
                    case 'n' -> '\n';
                    default -> next;
                });
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }
}
