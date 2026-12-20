package pointandlearn;

import net.sourceforge.tess4j.ITessAPI;
import net.sourceforge.tess4j.Tesseract;
import net.sourceforge.tess4j.TesseractException;
import net.sourceforge.tess4j.Word;

import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

// ocr on the selected box w/ tess4j
// needs eng.traineddata, checks ./tessdata, TESSDATA_PREFIX, normal install spots
// tesseract is trained on printed text: fancy/cursive letters like logos it mostly cant read
public class TextReader {

    // psm 6 = one block of text
    public static final int PAGE_SEG_MODE = 6;
    // psm 11 = sparse text, finds words scattered in a busy camera picture. tried if 6 finds nothing
    public static final int SPARSE_SEG_MODE = 11;
    public static final int SCALE = 2;
    // tesseract's own confidence 0-100. below this its usually junk like "oa" "Osh"
    public static final float MIN_CONFIDENCE = 55f;
    public static final float MIN_SHORT_CONFIDENCE = 75f; // 1-2 letter words

    // 1 word + where it is in the crop
    public record WordBox(String text, Rectangle box, float confidence) {
    }

    private final Tesseract tesseract = new Tesseract();
    private final String dataPath;

    public TextReader() {
        dataPath = findTessdata();
        if (dataPath != null) {
            tesseract.setDatapath(dataPath);
        }
        tesseract.setLanguage("eng");
        tesseract.setPageSegMode(PAGE_SEG_MODE);
        tesseract.setVariable("user_defined_dpi", "300");
    }

    // found traineddata?
    public boolean isReady() {
        return dataPath != null;
    }

    public String getDataPath() {
        return dataPath;
    }

    // gray + 2x bigger, tesseract way better on big gray text
    public static BufferedImage preprocess(BufferedImage crop) {
        int w = crop.getWidth() * SCALE;
        int h = crop.getHeight() * SCALE;
        BufferedImage gray = new BufferedImage(w, h, BufferedImage.TYPE_BYTE_GRAY);
        Graphics2D g = gray.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.drawImage(crop, 0, 0, w, h, null);
        g.dispose();
        return gray;
    }

    // good words + their boxes, junk dropped
    public synchronized List<WordBox> readWordBoxes(BufferedImage crop) throws TesseractException {
        if (!isReady()) {
            throw new TesseractException("OCR data (eng.traineddata) not found. "
                    + "Run scripts/download_assets.py or set TESSDATA_PREFIX.");
        }
        BufferedImage pre = preprocess(crop);
        List<WordBox> words = ocrWords(pre, PAGE_SEG_MODE);
        if (words.isEmpty()) {
            words = ocrWords(pre, SPARSE_SEG_MODE);
        }
        return words;
    }

    // cleaned words, no dupes, in order
    public List<String> readWords(BufferedImage crop) throws TesseractException {
        List<String> out = new ArrayList<>();
        for (WordBox w : readWordBoxes(crop)) {
            out.add(w.text());
        }
        return out;
    }

    private List<WordBox> ocrWords(BufferedImage pre, int pageSegMode) throws TesseractException {
        tesseract.setPageSegMode(pageSegMode);
        try {
            List<WordBox> raw = new ArrayList<>();
            for (Word w : tesseract.getWords(pre, ITessAPI.TessPageIteratorLevel.RIL_WORD)) {
                Rectangle b = w.getBoundingBox();
                raw.add(new WordBox(w.getText(),
                        new Rectangle(b.x / SCALE, b.y / SCALE, b.width / SCALE, b.height / SCALE), w.getConfidence()));
            }
            return filterWords(raw);
        } catch (Error e) {
            // tess4j native code throws Error (invalid memory access) not an exception
            throw new TesseractException("Tesseract failed: " + e.getMessage(), e);
        } finally {
            tesseract.setPageSegMode(PAGE_SEG_MODE);
        }
    }

    // clean each word, drop low confidence junk + dupes
    public static List<WordBox> filterWords(List<WordBox> raw) {
        List<WordBox> out = new ArrayList<>();
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        for (WordBox w : raw) {
            for (String word : extractWords(w.text())) {
                float needed = word.length() <= 2 ? MIN_SHORT_CONFIDENCE : MIN_CONFIDENCE;
                if (w.confidence() >= needed && !containsIgnoreCase(seen, word)) {
                    seen.add(word);
                    out.add(new WordBox(word, w.box(), w.confidence()));
                }
            }
        }
        return out;
    }

    // word they pointed at: closest to the fingertip, words below the finger count double
    // (people point just under a word)
    public static WordBox nearestWord(List<WordBox> words, Point target) {
        WordBox best = null;
        double bestDistance = Double.MAX_VALUE;
        for (WordBox w : words) {
            Rectangle b = w.box();
            double dx = Math.max(0, Math.max(b.x - target.x, target.x - (b.x + b.width)));
            double dy = Math.max(0, Math.max(b.y - target.y, target.y - (b.y + b.height)));
            if (b.y > target.y) {
                dy *= 2; // whole word is under the finger
            }
            double d = Math.hypot(dx, dy);
            if (d < bestDistance) {
                bestDistance = d;
                best = w;
            }
        }
        return best;
    }

    // remove junk ocr spits out like | ~ » numbers
    public static String clean(String raw) {
        if (raw == null) {
            return "";
        }
        // curly quotes -> straight, keep letters ' - and spaces
        String s = raw.replace('\u2019', '\'').replace('\u2018', '\'');
        s = s.replaceAll("[^A-Za-z'\\-\\s]", " ");
        return s.replaceAll("\\s+", " ").trim();
    }

    // split into words, drop 1 letter junk except a and I
    public static List<String> extractWords(String raw) {
        LinkedHashSet<String> words = new LinkedHashSet<>();
        for (String token : clean(raw).split(" ")) {
            String w = token.replaceAll("^['\\-]+|['\\-]+$", "");
            if (w.length() >= 2 || w.equals("a") || w.equals("I")) {
                if (!containsIgnoreCase(words, w)) {
                    words.add(w);
                }
            }
        }
        return new ArrayList<>(words);
    }

    private static boolean containsIgnoreCase(Iterable<String> words, String w) {
        for (String existing : words) {
            if (existing.equalsIgnoreCase(w)) {
                return true;
            }
        }
        return false;
    }

    private static String findTessdata() {
        List<String> candidates = new ArrayList<>();
        candidates.add("tessdata");
        String env = System.getenv("TESSDATA_PREFIX");
        if (env != null && !env.isBlank()) {
            candidates.add(env);
            candidates.add(new File(env, "tessdata").getPath());
        }
        candidates.add("C:/Program Files/Tesseract-OCR/tessdata");
        candidates.add("C:/Program Files (x86)/Tesseract-OCR/tessdata");
        candidates.add("/usr/share/tesseract-ocr/5/tessdata");
        candidates.add("/usr/share/tesseract-ocr/4.00/tessdata");
        candidates.add("/usr/share/tessdata");
        candidates.add("/opt/homebrew/share/tessdata");
        candidates.add("/usr/local/share/tessdata");
        for (String dir : candidates) {
            if (new File(dir, "eng.traineddata").isFile()) {
                return new File(dir).getAbsolutePath();
            }
        }
        return null;
    }
}
