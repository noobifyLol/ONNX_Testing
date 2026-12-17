package pointandlearn;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Point;
import java.awt.Rectangle;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CoreTest {

    // ------------------------------------------------------------- Cipher

    @Test
    void caesarShiftsLettersOnly() {
        assertEquals("Khoor, Zruog!", Cipher.caesar("Hello, World!", 3));
        assertEquals("Hello, World!", Cipher.caesar("Khoor, Zruog!", -3));
    }

    @Test
    void vigenereRoundTripsAnyText() {
        String text = "serendipity\t(noun) a happy accident — café 100%\n";
        byte[] enc = Cipher.encryptText(text, "pa55word");
        assertNotEquals(text, new String(enc, StandardCharsets.ISO_8859_1));
        assertEquals(text, Cipher.decryptText(enc, "pa55word"));
    }

    @Test
    void vigenereUsesEveryKeyByte() {
        // AAAA w/ key 1,2 -> shifts 1 2 1 2
        byte[] enc = Cipher.encrypt("AAAA".getBytes(StandardCharsets.US_ASCII), "\u0001\u0002");
        assertArrayEquals(new byte[]{'B', 'C', 'B', 'C'}, enc);
        // wraps at 256
        assertEquals(4, Cipher.encrypt(new byte[]{(byte) 250}, "\n")[0]);
    }

    @Test
    void emptyPasswordRejected() {
        assertThrows(IllegalArgumentException.class, () -> Cipher.encryptText("x", ""));
    }

    // ------------------------------------------------------------- Notebook

    @Test
    void entryEscapesTabsAndNewlines() {
        VocabEntry e = new VocabEntry("we\\ird", "line one\nline\ttwo", LocalDate.of(2026, 12, 17));
        assertEquals(e, VocabEntry.fromLine(e.toLine()));
        assertFalse(e.toLine().contains("\n"));
    }

    @Test
    void notebookSavesEncryptedAndReloads(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("notebook.dat");
        VocabNotebook nb = new VocabNotebook(file);
        nb.open("secret");
        assertTrue(nb.add(new VocabEntry("ephemeral", "(adjective) lasting a short time", LocalDate.now())));
        assertFalse(nb.add(new VocabEntry("Ephemeral", "dup", LocalDate.now())));
        nb.save();

        String onDisk = Files.readString(file, StandardCharsets.ISO_8859_1);
        assertFalse(onDisk.contains("ephemeral"), "word must not be stored in plain text");

        VocabNotebook again = new VocabNotebook(file);
        again.open("secret");
        assertEquals(1, again.getEntries().size());
        assertEquals("ephemeral", again.getEntries().get(0).word());

        assertThrows(VocabNotebook.WrongPasswordException.class, () -> new VocabNotebook(file).open("wrong"));
    }

    @Test
    void changePasswordReencrypts(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("nb.dat");
        VocabNotebook nb = new VocabNotebook(file);
        nb.open("old");
        nb.add(new VocabEntry("word", "def", LocalDate.now()));
        nb.save();
        nb.changePassword("new");
        assertThrows(VocabNotebook.WrongPasswordException.class, () -> new VocabNotebook(file).open("old"));
        VocabNotebook reopened = new VocabNotebook(file);
        reopened.open("new");
        assertEquals(1, reopened.getEntries().size());
    }

    @Test
    void emptyNotebookRoundTrips(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("nb.dat");
        VocabNotebook nb = new VocabNotebook(file);
        nb.open("pw");
        nb.save();
        VocabNotebook reopened = new VocabNotebook(file);
        reopened.open("pw");
        assertTrue(reopened.getEntries().isEmpty());
    }

    @Test
    void csvQuotesFields(@TempDir Path dir) throws Exception {
        VocabNotebook nb = new VocabNotebook(dir.resolve("nb.dat"));
        nb.open("pw");
        nb.add(new VocabEntry("say", "to \"speak\", out loud", LocalDate.of(2026, 1, 2)));
        Path csv = dir.resolve("out.csv");
        nb.exportCsv(csv);
        List<String> lines = Files.readAllLines(csv);
        assertEquals("Word,Definition,Date", lines.get(0));
        assertEquals("\"say\",\"to \"\"speak\"\", out loud\",2026-01-02", lines.get(1));
    }

    // ------------------------------------------------------------- Selection

    @Test
    void boundingBoxAddsPaddingAndClamps() {
        List<Point> trail = new ArrayList<>(List.of(new Point(100, 50), new Point(200, 80), new Point(150, 60)));
        assertEquals(new Rectangle(90, 40, 120, 50), SelectionController.boundingBox(trail, 10, 640, 480));

        List<Point> edge = List.of(new Point(3, 2), new Point(635, 478));
        assertEquals(new Rectangle(0, 0, 640, 480), SelectionController.boundingBox(edge, 10, 640, 480));
    }

    @Test
    void fingerCountSeesFistAndOpenHand() {
        assertEquals(4, handWithFingerLength(80).extendedFingerCount());
        assertEquals(0, handWithFingerLength(-30).extendedFingerCount());
        assertEquals(-1, PointResult.noHand().extendedFingerCount());
    }

    // wrist 0,200 joints y=100 tips y=100-tipOffset
    private static PointResult handWithFingerLength(int tipOffset) {
        List<Point> lm = new ArrayList<>();
        for (int i = 0; i < 21; i++) {
            lm.add(new Point(0, 120));
        }
        lm.set(0, new Point(0, 200));
        int[][] fingers = {{8, 6}, {12, 10}, {16, 14}, {20, 18}};
        for (int[] f : fingers) {
            lm.set(f[1], new Point(0, 100));
            lm.set(f[0], new Point(0, 100 - tipOffset));
        }
        return new PointResult(0, 0, true, lm.get(5), lm);
    }

    // ------------------------------------------------------------- OCR text cleaning

    @Test
    void cleanRemovesJunk() {
        assertEquals("Hello world", TextReader.clean("|Hello~ »world« 123"));
        assertEquals(List.of("Point", "and", "learn", "it's"),
                TextReader.extractWords("Point & and  learn, -it's- POINT x"));
        assertEquals(List.of(), TextReader.extractWords("| ~ 1 2 ."));
    }

    // ------------------------------------------------------------- Dictionary parsing

    @Test
    void parsesFreeDictionaryJson() throws Exception {
        String json = """
                [{"word":"hello","phonetic":"/həˈləʊ/","meanings":[
                  {"partOfSpeech":"noun","definitions":[{"definition":"\\"Hello!\\" or an equivalent greeting.","example":"she was getting polite nods and hellos"}]},
                  {"partOfSpeech":"verb","definitions":[{"definition":"To greet with \\"hello\\"."}]}]}]
                """;
        DictionaryClient.Definition d = DictionaryClient.parse("hello", json);
        assertEquals("hello", d.word());
        assertEquals("noun", d.partOfSpeech());
        assertTrue(d.definition().startsWith("\"Hello!\""));
        assertEquals("she was getting polite nods and hellos", d.example());
        assertTrue(d.moreMeanings().startsWith("(verb)"));
    }

    @Test
    void badDictionaryJsonGivesFriendlyError() {
        assertThrows(DictionaryClient.LookupException.class, () -> DictionaryClient.parse("x", "{\"title\":\"No Definitions Found\"}"));
        assertThrows(DictionaryClient.LookupException.class, () -> DictionaryClient.parse("x", "not json"));
    }

    @Test
    void normalizeKeepsWordCharacters() {
        assertEquals("don't", DictionaryClient.normalize("Don't!"));
        assertEquals("well-known", DictionaryClient.normalize("-Well-Known-"));
    }

    // ------------------------------------------------------------- Bridge JSON

    @Test
    void bridgeSmoothsTipWithQueue() {
        List<PointResult> got = new ArrayList<>();
        PythonBridge bridge = new PythonBridge(new java.io.File("."), List.of(), new PythonBridge.Listener() {
            @Override
            public void onFrame(java.awt.image.BufferedImage frame, PointResult point) {
                got.add(point);
            }

            @Override
            public void onMessage(String message, boolean error) {
            }
        });
        PythonBridge.TrackerMessage m = new PythonBridge.TrackerMessage();
        m.handFound = true;
        m.tip = new double[]{100, 100};
        assertEquals(100, bridge.toPointResult(m).x());
        m.tip = new double[]{200, 100};
        assertEquals(150, bridge.toPointResult(m).x()); // avg of 100 and 200
        m.handFound = false;
        assertFalse(bridge.toPointResult(m).holding());
        m.handFound = true;
        assertEquals(200, bridge.toPointResult(m).x()); // queue cleared when hand lost
    }

    // ------------------------------------------------------------- Log file

    @Test
    void logWritesToFileWithStackTrace(@TempDir Path dir) throws Exception {
        AppLog.init(dir);
        AppLog.info("hello log");
        AppLog.error("it broke", new IllegalStateException("boom"));
        AppLog.close();
        String text = Files.readString(dir.resolve("pointandlearn.log"));
        assertTrue(text.contains("INFO  [") && text.contains("hello log"));
        assertTrue(text.contains("ERROR [") && text.contains("it broke"));
        assertTrue(text.contains("IllegalStateException: boom")); // stack trace got written
    }
}
