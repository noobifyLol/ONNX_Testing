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
        assertTrue(bridge.toPointResult(m).drawing()); // helper didnt say = counts as drawing
        // 12/27: the hand that holds the page is a hand, but it doesnt draw
        m.drawing = false;
        m.tip = new double[]{700, 240};
        PointResult holds = bridge.toPointResult(m);
        assertTrue(holds.holding());
        assertFalse(holds.drawing());
        assertEquals(700, holds.x()); // not averaged with the other hand
    }

    // ------------------------------------------------------------- Voice

    @Test
    void voiceCommandsFromCommandGrammar() {
        assertEquals(VoiceCommands.Action.START, VoiceCommands.parse("start", 0.93, "commands").action());
        assertEquals(VoiceCommands.Action.END, VoiceCommands.parse("done", 0.90, "commands").action());
        assertEquals(VoiceCommands.Action.REPEAT, VoiceCommands.parse("Repeat.", 0.88, "commands").action());
        assertNull(VoiceCommands.parse("start", 0.40, "commands")); // not sure enough
        assertNull(VoiceCommands.parse("save", 0.95, "commands"));  // 12/20: saving isnt a voice thing anymore
        assertNull(VoiceCommands.parse("two", 0.95, "commands"));   // no numbered choices anymore
    }

    @Test
    void voiceCommandsFromDictationOnlyWhenWholeUtterance() {
        // windows hears a lone "end" as "And" or "N" (from the 12/20 wav tests)
        assertEquals(VoiceCommands.Action.END, VoiceCommands.parse("And", 0.73, "dictation").action());
        assertEquals(VoiceCommands.Action.END, VoiceCommands.parse("N", 0.90, "dictation").action());
        assertNull(VoiceCommands.parse("I want to start the movie tonight", 0.92, "dictation"));
        assertNull(VoiceCommands.parse("save it for the end of class", 0.84, "dictation"));
        assertNull(VoiceCommands.parse("hello", 0.94, "dictation")); // not "help"
        assertNull(VoiceCommands.parse("and", 0.20, "dictation"));
    }

    @Test
    void commandsWorkWhileTheAppTalks() {
        // 12/27 log: "end" 0.91 - ignored, app was talking
        assertEquals(VoiceCommands.Action.END,
                VoiceCommands.parseWhileTalking("end", 0.91, "commands", "Print or clear writing works").action());
        assertEquals(VoiceCommands.Action.START, VoiceCommands.parseWhileTalking("start", 0.93, "commands", "").action());
        // could be our own voice coming back thru the mic
        assertNull(VoiceCommands.parseWhileTalking("end", 0.91, "commands", "I can't see your hand"));
        assertNull(VoiceCommands.parseWhileTalking("start", 0.95, "commands", "or say start After"));
        // not sure enough, or just talking
        assertNull(VoiceCommands.parseWhileTalking("end", 0.70, "commands", ""));
        assertNull(VoiceCommands.parseWhileTalking("and", 0.90, "dictation", ""));
    }

    @Test
    void vocabularyIsJustTheCommands() {
        List<String> words = List.of(VoiceCommands.vocabulary().split(","));
        assertEquals(List.of("start", "end", "done", "finish", "repeat", "cancel", "help"), words);
    }

    @Test
    void narrationReadsTheTextAndNothingElse() {
        // all caps would get spelled out letter by letter, so lower case
        assertEquals("emergency exit this way", Narration.reading(List.of("EMERGENCY", "EXIT", "this", "way")));
        List<String> page = new ArrayList<>();
        for (int i = 0; i < Narration.MAX_READ_WORDS + 5; i++) {
            page.add("word");
        }
        assertTrue(Narration.reading(page).endsWith("word. And 5 more words."));
        DictionaryClient.Definition big = new DictionaryClient.Definition("big", "", "adjective",
                "Of great size", "a big house", "");
        // no "say save to keep it" any more (12/20)
        assertEquals("big. adjective. Of great size. For example: a big house.", Narration.definition(big));
        assertEquals("adjective. Of great size. For example: a big house.", Narration.meaning(big));
        assertTrue(Narration.help().contains("space bar"));
        assertFalse(Narration.help().contains("save"));
    }

    @Test
    void voiceBridgeReadsHelperLines() {
        List<String> got = new ArrayList<>();
        VoiceBridge bridge = new VoiceBridge(new java.io.File("."), new VoiceBridge.Listener() {
            @Override
            public void onVoiceReady(boolean listening, boolean speaking, String recognizer, String voice, String mic) {
                got.add("ready " + listening + " " + voice + " " + mic);
            }

            @Override
            public void onHeard(String text, double confidence, String grammar, boolean whileSpeaking, String justSaid) {
                got.add(text + " " + confidence + " " + grammar + " " + whileSpeaking + " " + justSaid);
            }

            @Override
            public void onMicLevel(int level) {
                got.add("level " + level);
            }

            @Override
            public void onVoiceMessage(String message, boolean error) {
                got.add((error ? "error " : "status ") + message);
            }

            @Override
            public void onMicProblem(String problem) {
                got.add("mic " + problem);
            }
        });
        bridge.handleLine("{\"type\":\"ready\",\"listening\":true,\"speaking\":true,\"recognizer\":\"x\",\"voice\":\"David\","
                + "\"mic\":\"Microphone Array (Intel\u00ae Smart\"}");
        bridge.handleLine("{\"type\":\"heard\",\"text\":\"start\",\"confidence\":0.97,\"grammar\":\"commands\",\"while_speaking\":true,\"said\":\"two one\"}");
        bridge.handleLine("{\"type\":\"level\",\"value\":42}");
        bridge.handleLine("{\"type\":\"signal\",\"problem\":\"NoSignal\"}");
        bridge.handleLine("{\"type\":\"error\",\"message\":\"no mic\"}");
        bridge.handleLine("not json");
        assertEquals(List.of("ready true David Microphone Array (Intel\u00ae Smart", "start 0.97 commands true two one",
                "level 42", "mic NoSignal", "error no mic"), got);
        assertEquals("one two three", VoiceBridge.oneLine("one\r\ntwo\tthree "));
    }

    @Test
    void beepsAreSixteenBitMono() {
        assertEquals(2 * 2 * 441, Sounds.tones(10, 660, 990).length); // 2 tones, 10 ms, 2 bytes per sample
    }

    // ------------------------------------------------------------- Pointing + OCR words

    @Test
    void pointingBoxIsAboveTheFingertipAndClamped() {
        // 22% of the width each side, 22% of the height above, 3% below
        assertEquals(new Rectangle(179, 134, 282, 120),
                SelectionController.pointingBox(new Point(320, 240), 640, 480));
        assertEquals(new Rectangle(358, 202, 564, 180),
                SelectionController.pointingBox(new Point(640, 360), 1280, 720)); // same shape at 720p
        Rectangle edge = SelectionController.pointingBox(new Point(10, 50), 640, 480);
        assertEquals(0, edge.x);
        assertEquals(0, edge.y);
        assertEquals(151, edge.width);
        assertEquals(64, edge.height);
    }

    // trail pts every 33 ms (30 fps) from these pts
    private static List<Long> times(int count) {
        List<Long> t = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            t.add(1000L + i * 33L);
        }
        return t;
    }

    private static void line(List<Point> pts, int x1, int y1, int x2, int y2, int steps) {
        for (int i = 1; i <= steps; i++) {
            pts.add(new Point(x1 + (x2 - x1) * i / steps, y1 + (y2 - y1) * i / steps));
        }
    }

    private static void rest(List<Point> pts, int x, int y, int frames) {
        for (int i = 0; i < frames; i++) {
            pts.add(new Point(x + (i % 3) - 1, y + (i % 2))); // a bit of shake
        }
    }

    @Test
    void pointingIsWhereTheFingerRested() {
        // 12/20 test: hand came in from the corner, then pointed. used to be one huge "circle"
        List<Point> pts = new ArrayList<>();
        line(pts, 1200, 700, 700, 420, 25);
        rest(pts, 700, 420, 20); // 0.66 s still
        SelectionController.Shape shape = SelectionController.classify(pts, times(pts.size()), 1280, 720);
        assertEquals(SelectionController.Kind.POINTED, shape.kind());
        assertTrue(shape.aim().distance(new Point(700, 420)) < 3, shape.aim().toString());
    }

    @Test
    void circleIsAClosedLoop() {
        List<Point> pts = new ArrayList<>();
        line(pts, 1200, 700, 800, 400, 20); // came in
        for (int i = 0; i <= 40; i++) {     // went round a word at (640, 400)
            double a = 2 * Math.PI * i / 40;
            pts.add(new Point((int) (640 + 160 * Math.cos(a)), (int) (400 + 60 * Math.sin(a))));
        }
        rest(pts, 800, 400, 20);           // stopped where the circle started, pressed End
        SelectionController.Shape shape = SelectionController.classify(pts, times(pts.size()), 1280, 720);
        assertEquals(SelectionController.Kind.CIRCLED, shape.kind());
        Rectangle box = SelectionController.boundingBox(pts.subList(shape.from(), shape.to() + 1), 0, 1280, 720);
        assertTrue(box.contains(new Rectangle(500, 360, 280, 80)), box.toString()); // the word
        assertTrue(box.width < 360, "came-in part isnt in the box: " + box);
    }

    @Test
    void overshootAndComeBackIsNotACircle() {
        List<Point> pts = new ArrayList<>();
        line(pts, 1000, 650, 600, 300, 20); // went past the word
        line(pts, 600, 300, 700, 400, 6);   // came back down to it
        rest(pts, 700, 400, 20);
        assertEquals(SelectionController.Kind.POINTED,
                SelectionController.classify(pts, times(pts.size()), 1280, 720).kind());
    }

    @Test
    void circledThenPointedSomewhereElseIsPointing() {
        List<Point> pts = new ArrayList<>();
        for (int i = 0; i <= 40; i++) {
            double a = 2 * Math.PI * i / 40;
            pts.add(new Point((int) (300 + 120 * Math.cos(a)), (int) (200 + 50 * Math.sin(a))));
        }
        line(pts, 420, 200, 900, 550, 15);
        rest(pts, 900, 550, 34); // 1.1 s still
        SelectionController.Shape shape = SelectionController.classify(pts, times(pts.size()), 1280, 720);
        assertEquals(SelectionController.Kind.POINTED, shape.kind());
        assertTrue(shape.aim().distance(new Point(900, 550)) < 3);
    }

    @Test
    void leavingAfterPointingStillReadsTheWord() {
        // the hand has to go away at some point, the last pts are just it leaving
        List<Point> pts = new ArrayList<>();
        line(pts, 100, 700, 600, 380, 15);
        rest(pts, 600, 380, 25);
        line(pts, 600, 380, 20, 700, 8);
        SelectionController.Shape shape = SelectionController.classify(pts, times(pts.size()), 1280, 720, true);
        assertEquals(SelectionController.Kind.POINTED, shape.kind());
        assertTrue(shape.aim().distance(new Point(600, 380)) < 5, shape.aim().toString());
    }

    @Test
    void circleWinsOverTheHandLeaving() {
        // 12/27 video, 1st try: circle was fine, then the hand left to press End. box = flat strip over the ceiling
        List<Point> pts = new ArrayList<>();
        for (int i = 0; i <= 50; i++) {
            double a = 2 * Math.PI * i / 50;
            pts.add(new Point((int) (680 + 200 * Math.cos(a)), (int) (330 + 90 * Math.sin(a))));
        }
        line(pts, 880, 330, 640, 245, 8);
        line(pts, 640, 245, 290, 230, 10);
        line(pts, 290, 230, 780, 250, 10); // this went back and forth
        SelectionController.Shape shape = SelectionController.classify(pts, times(pts.size()), 1280, 720, true);
        assertEquals(SelectionController.Kind.CIRCLED, shape.kind());
        Rectangle box = SelectionController.boundingBox(pts.subList(shape.from(), shape.to() + 1), 0, 1280, 720);
        assertTrue(box.contains(new Rectangle(500, 250, 360, 160)), box.toString()); // circle is 480-880, 240-420
    }

    @Test
    void almostClosedCircleCounts() {
        List<Point> pts = new ArrayList<>();
        for (int i = 0; i <= 40; i++) {
            double a = 1.5 * Math.PI * i / 40; // 3/4 of the way around
            pts.add(new Point((int) (600 + 150 * Math.cos(a)), (int) (350 + 80 * Math.sin(a))));
        }
        assertEquals(SelectionController.Kind.CIRCLED,
                SelectionController.classify(pts, times(pts.size()), 1280, 720).kind());
        assertFalse(SelectionController.isClosedCircle(pts, 1280), "not done yet, dont stop by itself");
        for (int i = 1; i <= 12; i++) {
            double a = 1.5 * Math.PI + 0.5 * Math.PI * i / 12;
            pts.add(new Point((int) (600 + 150 * Math.cos(a)), (int) (350 + 80 * Math.sin(a))));
        }
        assertTrue(SelectionController.isClosedCircle(pts, 1280));
    }

    // fingertip in the 12/27 video, 2nd try: frame (15 fps), x, y. finger went around the whole page
    private static final int[] VIDEO_TRAIL = {
            318, 576, 286, 319, 566, 281, 322, 564, 116, 340, 890, 407, 341, 860, 421, 342, 826, 491,
            343, 859, 458, 344, 934, 365, 345, 871, 496, 346, 856, 503, 347, 913, 464, 348, 942, 442,
            349, 950, 427, 350, 863, 454, 351, 949, 436, 352, 949, 437, 353, 951, 386, 355, 1014, 158,
            356, 1028, 120, 357, 1000, 109, 358, 992, 80, 359, 896, 66, 360, 896, 64, 361, 849, 74,
            366, 676, 127, 367, 708, 130, 368, 648, 138, 369, 625, 139, 370, 626, 137, 371, 612, 133,
            372, 566, 128, 373, 534, 101, 374, 536, 103, 375, 524, 95, 376, 501, 109, 377, 487, 115,
            378, 479, 126, 379, 461, 132};

    @Test
    void trailFromTheVideoCoversThePage() {
        List<Point> pts = new ArrayList<>();
        List<Long> times = new ArrayList<>();
        for (int i = 0; i < VIDEO_TRAIL.length; i += 3) {
            times.add(VIDEO_TRAIL[i] * 1000L / 15);
            pts.add(new Point(VIDEO_TRAIL[i + 1], VIDEO_TRAIL[i + 2]));
        }
        SelectionController.Shape shape = SelectionController.classify(pts, times, 1280, 715, true);
        assertEquals(SelectionController.Kind.CIRCLED, shape.kind());
        Rectangle box = SelectionController.boundingBox(pts.subList(shape.from(), shape.to() + 1), 0, 1280, 715);
        Rectangle page = new Rectangle(520, 100, 480, 290);
        Rectangle both = box.intersection(page);
        assertTrue(both.width * both.height > 0.75 * page.width * page.height, box.toString());
        assertTrue(box.width * box.height < 2.2 * page.width * page.height, "not way too big: " + box);
    }

    @Test
    void sharpestFrameWins() {
        java.awt.image.BufferedImage sharp = new java.awt.image.BufferedImage(90, 60, java.awt.image.BufferedImage.TYPE_INT_RGB);
        java.awt.image.BufferedImage blurry = new java.awt.image.BufferedImage(90, 60, java.awt.image.BufferedImage.TYPE_INT_RGB);
        for (int x = 0; x < 90; x++) {
            for (int y = 0; y < 60; y++) {
                sharp.setRGB(x, y, x / 3 % 2 == 0 ? 0xffffff : 0);
                blurry.setRGB(x, y, x / 3 % 2 == 0 ? 0x909090 : 0x707070);
            }
        }
        Rectangle all = new Rectangle(0, 0, 90, 60);
        assertTrue(SelectionController.sharpness(sharp, all) > 5 * SelectionController.sharpness(blurry, all));
    }

    @Test
    void circledWordsArentCutOff() {
        List<TextReader.WordBox> words = new ArrayList<>();
        for (int line = 0; line < 4; line++) {
            for (int i = 0; i < 6; i++) {
                words.add(new TextReader.WordBox("w" + line + i, new Rectangle(100 + i * 60, 100 + line * 30, 50, 18), 95, line));
            }
        }
        // sloppy circle over the middle of all 4 lines = the whole lines
        assertEquals(24, TextReader.circledWords(words, new Rectangle(190, 90, 160, 130)).size());
        // around 1 word = just that word, even if the circle cuts it a bit
        assertEquals("w12", TextReader.joinText(TextReader.circledWords(words, new Rectangle(228, 126, 38, 25))));
        assertEquals(List.of(), TextReader.circledWords(words, new Rectangle(600, 500, 50, 50)));
        assertEquals(new Rectangle(95, 95, 360, 118), TextReader.around(words, 5, 1280, 720));
    }

    // plays frames into the controller like the camera does
    private static List<String> play(int ms, java.util.function.IntFunction<PointResult> hand) throws Exception {
        return play(ms, hand, new SelectionController.Selection[1]);
    }

    private static List<String> play(int ms, java.util.function.IntFunction<PointResult> hand,
                                     SelectionController.Selection[] result) throws Exception {
        List<String> got = java.util.Collections.synchronizedList(new ArrayList<>());
        SelectionController sc = new SelectionController(new SelectionController.Listener() {
            @Override
            public void onSelectionFinished(SelectionController.Selection selection) {
                result[0] = selection;
                got.add(selection.kind().toString());
            }

            @Override
            public void onSelectionFailed(String reason) {
                got.add("failed");
            }

            @Override
            public void onRepaint() {
            }

            @Override
            public void onFinishedByItself(String why) {
                got.add(why);
            }

            @Override
            public void onHandAwayPlease() {
                got.add("hand away please");
            }
        });
        java.awt.image.BufferedImage frame = new java.awt.image.BufferedImage(1280, 720, java.awt.image.BufferedImage.TYPE_INT_RGB);
        sc.setCountdownSeconds(1);
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            sc.onFrame(frame, PointResult.noHand());
            sc.start(true);
        });
        Thread.sleep(1100);
        long start = System.currentTimeMillis();
        int t;
        while ((t = (int) (System.currentTimeMillis() - start)) < ms && sc.getState() != SelectionController.State.PROCESSING) {
            PointResult p = hand.apply(t);
            javax.swing.SwingUtilities.invokeAndWait(() -> sc.onFrame(frame, p));
            Thread.sleep(25);
        }
        javax.swing.SwingUtilities.invokeAndWait(sc::cancel);
        return got;
    }

    @Test
    void stopsByItselfWhenTheFingerIsHeldStill() throws Exception {
        assertEquals(List.of("finger held still", "POINTED"),
                play(4000, t -> new PointResult(640, 360, true, null, List.of())));
    }

    @Test
    void otherHandTakesOverFromTheOneHoldingTheCan() throws Exception {
        // 12/27 can picture: hand 1 holds the can and looks like pointing, after 2 s hand 2 draws the circle.
        // used to end after 1.5 s ("finger held still") on the hand with the can
        SelectionController.Selection[] result = new SelectionController.Selection[1];
        List<String> got = play(8000, t -> {
            if (t < 2000) {
                return new PointResult(300, 150, true, true, null, List.of(), 1);
            }
            if (t > 4000) {
                return PointResult.noHand();
            }
            double a = 2 * Math.PI * Math.min(1, (t - 2000) / 1200.0);
            return new PointResult((int) (840 + 150 * Math.cos(a)), (int) (400 + 100 * Math.sin(a)), true, true, null,
                    List.of(), 2);
        }, result);
        assertEquals("circle closed", got.get(0));
        assertEquals("CIRCLED", got.get(got.size() - 1));
        assertTrue(result[0].box().x > 600, result[0].box().toString()); // nothing from the hand with the can
    }

    @Test
    void circleWaitsForTheHandToGoAway() throws Exception {
        // around in 1.2 s, stays there till 2.6 s, then its gone
        List<String> got = play(6000, t -> {
            if (t > 2600) {
                return PointResult.noHand();
            }
            double a = 2 * Math.PI * Math.min(1, t / 1200.0);
            return new PointResult((int) (640 + 200 * Math.cos(a)), (int) (360 + 100 * Math.sin(a)), true, null, List.of());
        });
        assertEquals(List.of("circle closed", "hand away please", "CIRCLED"), got);
    }

    @Test
    void timeWithoutAHandIsntHoldingStill() {
        List<Point> pts = new ArrayList<>();
        List<Long> times = new ArrayList<>();
        for (int i = 0; i < 10; i++) { // 0.3 s, gone for 2 s, back for 0.3 s in the same spot
            pts.add(new Point(900 + i, 500));
            times.add(i < 5 ? i * 60L : 2000 + i * 60L);
        }
        assertEquals(240, SelectionController.restingTime(pts, times, 60));
        assertEquals(null, SelectionController.lastRest(pts, times, 600, 60));
    }

    @Test
    void losingTheHandForAMomentDoesntEndIt() throws Exception {
        // 12/27 video, 2nd try: seen for 0.3 s, lost for 2 s, then it drew the circle
        List<String> got = play(9000, t -> {
            if (t < 300) {
                return new PointResult(900 + t / 15, 500, true, null, List.of());
            }
            if (t < 2300 || t > 4200) {
                return PointResult.noHand();
            }
            double a = 2 * Math.PI * Math.min(1, (t - 2300) / 1200.0);
            return new PointResult((int) (640 + 200 * Math.cos(a)), (int) (360 + 100 * Math.sin(a)), true, null, List.of());
        });
        assertEquals("CIRCLED", got.get(got.size() - 1));
        assertTrue(got.get(0).equals("circle closed"), got.toString());
    }

    @Test
    void holdingHandDoesntDraw() throws Exception {
        // 12/27 video: only the hand that holds the page is there. used to draw and select with it
        assertEquals(List.of(), play(2500, t -> new PointResult(760, 240, true, false, null, List.of())));
    }

    @Test
    void noHandReadsTheWholePicture() throws Exception {
        List<SelectionController.Selection> got = new ArrayList<>();
        SelectionController sc = new SelectionController(new SelectionController.Listener() {
            @Override
            public void onSelectionFinished(SelectionController.Selection selection) {
                got.add(selection);
            }

            @Override
            public void onSelectionFailed(String reason) {
                got.add(null);
            }

            @Override
            public void onRepaint() {
            }
        });
        java.awt.image.BufferedImage frame = new java.awt.image.BufferedImage(320, 180, java.awt.image.BufferedImage.TYPE_INT_RGB);
        sc.setCountdownSeconds(1);
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            sc.onFrame(frame, PointResult.noHand());
            sc.start(true);
        });
        assertTrue(sc.isWaitingForEnd());
        Thread.sleep(1400); // countdown ticks on the swing thread
        boolean[] ended = new boolean[1];
        javax.swing.SwingUtilities.invokeAndWait(() -> ended[0] = sc.finishDrawing());
        assertTrue(ended[0], "was drawing after the countdown");
        assertEquals(1, got.size());
        assertEquals(SelectionController.Kind.WHOLE_VIEW, got.get(0).kind());
        assertEquals(320, got.get(0).crop().getWidth());
        assertEquals(SelectionController.State.PROCESSING, sc.getState());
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
        List<TextReader.WordBox> kept = TextReader.filterWords(raw);
        // repeats stay, the text is read out as it is
        assertEquals(List.of("BIG", "WORDS", "is", "big"), kept.stream().map(TextReader.WordBox::text).toList());
        assertEquals(List.of("BIG", "WORDS", "is"), TextReader.distinctWords(kept)); // word buttons
    }

    @Test
    void wordsComeOutLineByLine() {
        // psm 11 gives words jumbled like this
        List<TextReader.WordBox> jumbled = List.of(
                new TextReader.WordBox("door", new Rectangle(120, 52, 40, 16), 90),
                new TextReader.WordBox("Keep", new Rectangle(10, 10, 40, 18), 90),
                new TextReader.WordBox("closed", new Rectangle(10, 50, 60, 18), 90),
                new TextReader.WordBox("this", new Rectangle(60, 12, 35, 16), 90));
        assertEquals("Keep this closed door", TextReader.joinText(TextReader.readingOrder(jumbled)));
    }

    @Test
    void lightIsEvenedOutHalfWay() {
        // bright on the left, dark on the right (window behind the page), blank page
        java.awt.image.BufferedImage gray = new java.awt.image.BufferedImage(400, 120, java.awt.image.BufferedImage.TYPE_BYTE_GRAY);
        for (int x = 0; x < 400; x++) {
            for (int y = 0; y < 120; y++) {
                gray.getRaster().setSample(x, y, 0, 240 - x / 4); // 240 -> 141
            }
        }
        TextReader.flattenLight(gray);
        double left = gray.getRaster().getSample(40, 60, 0);
        double right = gray.getRaster().getSample(360, 60, 0);
        // 230 vs 150 = 1.53x brighter before, half way evened out = about 1.24x
        assertTrue(left / right < 1.3 && left / right > 1.15, "left " + left + " right " + right);
        int top = gray.getRaster().getSample(200, 5, 0);
        int bottom = gray.getRaster().getSample(200, 115, 0);
        assertTrue(Math.abs(top - bottom) <= 2, "same light top to bottom");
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
        assertTrue(words.get(1).box().x + words.get(1).box().width <= 262);
    }

    @Test
    void ocrReadsTextWithAShadowAcrossIt() throws Exception {
        TextReader reader = new TextReader();
        assumeTrue(reader.isReady(), "tessdata/eng.traineddata not downloaded");
        // page lit from the left, dark on the right, like the backlit room in the 12/20 test
        java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(360, 60, java.awt.image.BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D g = img.createGraphics();
        g.setPaint(new java.awt.GradientPaint(0, 0, new java.awt.Color(235, 235, 230), 360, 0, new java.awt.Color(95, 95, 92)));
        g.fillRect(0, 0, 360, 60);
        g.setColor(new java.awt.Color(40, 40, 40));
        g.setRenderingHint(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING, java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setFont(new java.awt.Font("Serif", java.awt.Font.PLAIN, 22));
        g.drawString("emergency exit left side", 10, 38);
        g.dispose();
        assertEquals("emergency exit left side", TextReader.joinText(reader.readWordBoxes(img)));
    }

    // ------------------------------------------------------------- ocr.py (handwriting)

    @Test
    void ocrAnswerBecomesWordBoxes() {
        OcrBridge.OcrMessage msg = new OcrBridge(new java.io.File("."), m -> { }).parse(
                "{\"type\":\"words\",\"id\":3,\"ms\":90,\"words\":["
                        + "{\"text\":\"Free!\",\"x\":10,\"y\":20,\"w\":90,\"h\":40,\"confidence\":98.5},"
                        + "{\"text\":\"1\",\"x\":0,\"y\":0,\"w\":5,\"h\":40,\"confidence\":99},"
                        + "{\"text\":\"ST\",\"x\":0,\"y\":0,\"w\":50,\"h\":40,\"confidence\":55}]}");
        List<TextReader.WordBox> words = OcrBridge.toWordBoxes(msg);
        // same junk rules as tesseract: no digits, no unsure 2 letter words
        assertEquals("Free", TextReader.joinText(words));
        assertEquals(new java.awt.Rectangle(10, 20, 90, 40), words.get(0).box());
    }

    @Test
    void noOcrHelperMeansNullSoTesseractIsUsed(@TempDir Path empty) {
        try (OcrBridge ocr = new OcrBridge(empty.toFile(), m -> { })) {
            ocr.start(); // no ocr.py in there
            assertEquals(null, ocr.read(handwrittenCat()));
        }
    }

    // needs rapidocr installed, skipped if not
    @Test
    void readsHandwritingLikeTheClassroomVideo() {
        try (OcrBridge ocr = new OcrBridge(new java.io.File(".").getAbsoluteFile(), m -> { })) {
            ocr.start();
            List<TextReader.WordBox> words = ocr.read(handwrittenCat());
            assumeTrue(words != null, "rapidocr not installed (vision_tracker/requirements.txt)");
            assertEquals("CAT", TextReader.joinText(words));
            // 2nd picture has to work too (rapidocr remembers settings between calls)
            assertEquals("CAT", TextReader.joinText(ocr.read(handwrittenCat())));
            java.awt.image.BufferedImage blank = new java.awt.image.BufferedImage(300, 150, java.awt.image.BufferedImage.TYPE_INT_RGB);
            assertEquals(List.of(), ocr.read(blank));
        }
    }

    // CAT in thin crooked pen strokes on dim blue-ish paper, like the 12/23 video
    private static java.awt.image.BufferedImage handwrittenCat() {
        java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(520, 260, java.awt.image.BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D g = img.createGraphics();
        g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
        g.setPaint(new java.awt.GradientPaint(0, 0, new java.awt.Color(70, 85, 100), 520, 0, new java.awt.Color(100, 118, 135)));
        g.fillRect(0, 0, 520, 260);
        g.setColor(new java.awt.Color(28, 32, 45));
        g.setStroke(new java.awt.BasicStroke(5, java.awt.BasicStroke.CAP_ROUND, java.awt.BasicStroke.JOIN_ROUND));
        g.drawArc(90, 75, 90, 105, 60, 235);
        g.drawLine(205, 180, 243, 78);
        g.drawLine(243, 78, 290, 176);
        g.drawLine(216, 142, 276, 136);
        g.drawLine(305, 82, 395, 74);
        g.drawLine(350, 79, 356, 178);
        g.dispose();
        return img;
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
