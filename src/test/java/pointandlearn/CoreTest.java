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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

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

    // ------------------------------------------------------------- Voice

    @Test
    void voiceCommandsFromCommandGrammar() {
        assertEquals(VoiceCommands.Action.START, VoiceCommands.parse("start", 0.93, "commands").action());
        assertEquals(VoiceCommands.Action.END, VoiceCommands.parse("done", 0.90, "commands").action());
        VoiceCommands.Command two = VoiceCommands.parse("two", 0.94, "commands");
        assertEquals(VoiceCommands.Action.CHOOSE, two.action());
        assertEquals(2, two.number());
        assertNull(VoiceCommands.parse("start", 0.40, "commands")); // not sure enough
    }

    @Test
    void voiceCommandsFromDictationOnlyWhenWholeUtterance() {
        // windows hears a lone "end" as "And" or "N" (from the 12/20 wav tests)
        assertEquals(VoiceCommands.Action.END, VoiceCommands.parse("And", 0.73, "dictation").action());
        assertEquals(VoiceCommands.Action.END, VoiceCommands.parse("N", 0.90, "dictation").action());
        assertEquals(3, VoiceCommands.parse("3", 0.8, "dictation").number());
        assertNull(VoiceCommands.parse("I want to start the movie tonight", 0.92, "dictation"));
        assertNull(VoiceCommands.parse("save it for the end of class", 0.84, "dictation"));
        assertNull(VoiceCommands.parse("hello", 0.94, "dictation")); // not "help"
        assertNull(VoiceCommands.parse("and", 0.20, "dictation"));
    }

    @Test
    void vocabularyHasCommandsAndNumbers() {
        List<String> words = List.of(VoiceCommands.vocabulary().split(","));
        assertTrue(words.containsAll(List.of("start", "end", "done", "save", "repeat", "cancel", "help", "one", "nine")));
        assertFalse(words.contains("ten"));
    }

    @Test
    void narrationNumbersTheChoices() {
        String said = Narration.choices(List.of("BIG", "words", "hello"));
        assertEquals("I found 3 words. 1, big. 2, words. 3, hello. Say the number of the word you want.", said);
        String def = Narration.definition(new DictionaryClient.Definition("big", "", "adjective",
                "Of great size", "a big house", ""), false);
        assertEquals("big. adjective. Of great size. For example: a big house. "
                + "Say save to keep it, or repeat to hear it again.", def);
    }

    @Test
    void voiceBridgeReadsHelperLines() {
        List<String> got = new ArrayList<>();
        VoiceBridge bridge = new VoiceBridge(new java.io.File("."), new VoiceBridge.Listener() {
            @Override
            public void onVoiceReady(boolean listening, boolean speaking, String recognizer, String voice) {
                got.add("ready " + listening + " " + voice);
            }

            @Override
            public void onHeard(String text, double confidence, String grammar, boolean whileSpeaking) {
                got.add(text + " " + confidence + " " + grammar + " " + whileSpeaking);
            }

            @Override
            public void onMicLevel(int level) {
                got.add("level " + level);
            }

            @Override
            public void onVoiceMessage(String message, boolean error) {
                got.add((error ? "error " : "status ") + message);
            }
        });
        bridge.handleLine("{\"type\":\"ready\",\"listening\":true,\"speaking\":true,\"recognizer\":\"x\",\"voice\":\"David\"}");
        bridge.handleLine("{\"type\":\"heard\",\"text\":\"start\",\"confidence\":0.97,\"grammar\":\"commands\",\"while_speaking\":false}");
        bridge.handleLine("{\"type\":\"level\",\"value\":42}");
        bridge.handleLine("{\"type\":\"error\",\"message\":\"no mic\"}");
        bridge.handleLine("not json");
        assertEquals(List.of("ready true David", "start 0.97 commands false", "level 42", "error no mic"), got);
        assertEquals("one two three", VoiceBridge.oneLine("one\r\ntwo\tthree "));
    }

    @Test
    void beepsAreSixteenBitMono() {
        assertEquals(2 * 2 * 441, Sounds.tones(10, 660, 990).length); // 2 tones, 10 ms, 2 bytes per sample
    }

    // ------------------------------------------------------------- Pointing + OCR words

    @Test
    void pointingBoxIsAboveTheFingertipAndClamped() {
        assertEquals(new Rectangle(170, 130, 300, 125),
                SelectionController.pointingBox(new Point(320, 240), 640, 480));
        Rectangle edge = SelectionController.pointingBox(new Point(10, 50), 640, 480);
        assertEquals(0, edge.x);
        assertEquals(0, edge.y);
        assertEquals(160, edge.width);
        assertEquals(65, edge.height);
    }

    @Test
    void fingertipIsAverageOfLastPoints() {
        List<Point> trail = List.of(new Point(0, 0), new Point(100, 100), new Point(110, 90), new Point(90, 110));
        assertEquals(new Point(100, 100), SelectionController.averageOfLast(trail, 3));
    }

    @Test
    void lowConfidenceJunkIsDropped() {
        List<TextReader.WordBox> raw = List.of(
                new TextReader.WordBox("BIG", new Rectangle(0, 0, 30, 15), 96),
                new TextReader.WordBox("WORDS,", new Rectangle(40, 0, 60, 15), 96),
                new TextReader.WordBox("oa", new Rectangle(0, 30, 10, 10), 40),   // 12/18 junk
                new TextReader.WordBox("Osh", new Rectangle(20, 30, 20, 10), 45),
                new TextReader.WordBox("is", new Rectangle(50, 30, 10, 10), 82),
                new TextReader.WordBox("big", new Rectangle(70, 30, 20, 10), 90)); // dupe
        List<String> kept = TextReader.filterWords(raw).stream().map(TextReader.WordBox::text).toList();
        assertEquals(List.of("BIG", "WORDS", "is"), kept);
    }

    @Test
    void pointedWordIsTheOneJustAboveTheFinger() {
        List<TextReader.WordBox> words = List.of(
                new TextReader.WordBox("left", new Rectangle(0, 0, 40, 15), 90),
                new TextReader.WordBox("target", new Rectangle(60, 10, 50, 15), 90),   // ends 5 px above finger
                new TextReader.WordBox("below", new Rectangle(60, 40, 50, 15), 90));   // starts 10 px below
        assertEquals("target", TextReader.nearestWord(words, new Point(80, 30)).text());
    }

    @Test
    void ocrReadsPrintedWordWithBoxes() throws Exception {
        TextReader reader = new TextReader();
        assumeTrue(reader.isReady(), "tessdata/eng.traineddata not downloaded");
        java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(260, 50, java.awt.image.BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D g = img.createGraphics();
        g.setColor(java.awt.Color.WHITE);
        g.fillRect(0, 0, 260, 50);
        g.setColor(java.awt.Color.BLACK);
        g.setRenderingHint(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING, java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setFont(new java.awt.Font("Serif", java.awt.Font.PLAIN, 22));
        g.drawString("happy serendipity", 10, 32);
        g.dispose();
        List<TextReader.WordBox> words = reader.readWordBoxes(img);
        assertEquals(List.of("happy", "serendipity"), words.stream().map(TextReader.WordBox::text).toList());
        // box is in crop px (not the 2x image): "serendipity" is right of "happy"
        assertTrue(words.get(1).box().x > words.get(0).box().x + words.get(0).box().width - 2);
        assertTrue(words.get(1).box().x + words.get(1).box().width <= 260);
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
