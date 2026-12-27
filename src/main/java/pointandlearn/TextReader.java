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
import java.awt.image.DataBufferByte;
import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

// backup ocr w/ tess4j, only used if ocr.py (OcrBridge) isnt there. word cleanup here is used by both
// needs eng.traineddata, checks ./tessdata, TESSDATA_PREFIX, normal install spots
// tesseract is trained on printed text: fancy/cursive letters like logos it mostly cant read
// biggest thing for camera pictures is letter size: x height under ~7 px = nothing read
// (12/20 test on fake webcam pictures), so the camera runs at 1280x720 now
public class TextReader {

    // psm 6 = one block of text
    public static final int PAGE_SEG_MODE = 6;
    // psm 11 = sparse text, finds words scattered in a busy camera picture. tried if 6 does badly
    public static final int SPARSE_SEG_MODE = 11;
    public static final int SCALE = 2;
    // whole 1280 px camera picture at 2x is slow (~2 s), 1.5x is enough
    public static final double BIG_SCALE = 1.5;
    public static final int BIG_WIDTH = 800;
    // psm 6 result this weak = also try psm 11, keep the better one
    private static final int GOOD_WORD_COUNT = 3;
    private static final float GOOD_MEAN_CONFIDENCE = 75f;
    private static final int MIN_STRETCH_RANGE = 80;
    private static final double PAPER = 235; // what a lit page comes out as
    // tesseract's own confidence 0-100. below this its usually junk like "oa" "Osh"
    public static final float MIN_CONFIDENCE = 55f;
    public static final float MIN_SHORT_CONFIDENCE = 75f; // 1-2 letter words

    // 1 word + where it is in the crop. line = words with the same number are on the same line, -1 = dont know
    public record WordBox(String text, Rectangle box, float confidence, int line) {
        public WordBox(String text, Rectangle box, float confidence) {
            this(text, box, confidence, -1);
        }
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

    public static double scaleFor(BufferedImage crop) {
        return crop.getWidth() > BIG_WIDTH ? BIG_SCALE : SCALE;
    }

    // gray, bigger, light evened out. tesseract is way better on big gray text w/ a flat background.
    // tried on fake webcam pictures (12/20): evening out the light read 14% more real words,
    // sharpening + black/white made it worse
    public static BufferedImage preprocess(BufferedImage crop) {
        double scale = scaleFor(crop);
        int w = Math.max(1, (int) Math.round(crop.getWidth() * scale));
        int h = Math.max(1, (int) Math.round(crop.getHeight() * scale));
        BufferedImage gray = new BufferedImage(w, h, BufferedImage.TYPE_BYTE_GRAY);
        Graphics2D g = gray.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.drawImage(crop, 0, 0, w, h, null);
        g.dispose();
        stretch(flattenLight(gray));
        return gray;
    }

    // divide by a very blurry copy of the picture = shadows + a bright window on one side fade.
    // only half way (divide by the square root): all the way turns the dark desk around a page
    // and dense lines of text white + noisy. on fake webcam pictures (12/20):
    //   no evening out 241 right / 39 junk words, half way 280 / 33, all the way 184 / 101
    // done on the raw pixel values: java's own scaling of a gray image changes the values
    // (gray color space), then the copy doesnt match the picture
    static BufferedImage flattenLight(BufferedImage gray) {
        int w = gray.getWidth();
        int h = gray.getHeight();
        int sw = Math.max(1, w / 24);
        int sh = Math.max(1, h / 24);
        byte[] p = pixels(gray);
        // average of each ~24x24 cell
        long[] sum = new long[sw * sh];
        int[] count = new int[sw * sh];
        for (int y = 0; y < h; y++) {
            int cy = Math.min(sh - 1, y * sh / h);
            for (int x = 0; x < w; x++) {
                int cell = cy * sw + Math.min(sw - 1, x * sw / w);
                sum[cell] += p[y * w + x] & 255;
                count[cell]++;
            }
        }
        byte[] small = new byte[sw * sh];
        for (int i = 0; i < small.length; i++) {
            small[i] = (byte) (sum[i] / Math.max(1, count[i]));
        }
        // brightest of the 3x3 around each cell (so dark letters dont count as background), then
        // darkest of that (so one side doesnt come out brighter than it is)
        small = neighbors(neighbors(small, sw, sh, true), sw, sh, false);
        // blend the 4 nearest cells for each pixel = smooth background, divide by it
        for (int y = 0; y < h; y++) {
            double fy = Math.max(0, Math.min(sh - 1, (y + 0.5) * sh / h - 0.5));
            int y0 = (int) fy;
            int y1 = Math.min(sh - 1, y0 + 1);
            double ty = fy - y0;
            for (int x = 0; x < w; x++) {
                double fx = Math.max(0, Math.min(sw - 1, (x + 0.5) * sw / w - 0.5));
                int x0 = (int) fx;
                int x1 = Math.min(sw - 1, x0 + 1);
                double tx = fx - x0;
                double top = (small[y0 * sw + x0] & 255) * (1 - tx) + (small[y0 * sw + x1] & 255) * tx;
                double bottom = (small[y1 * sw + x0] & 255) * (1 - tx) + (small[y1 * sw + x1] & 255) * tx;
                double background = top * (1 - ty) + bottom * ty;
                double divide = Math.sqrt(Math.max(1.0, background) * PAPER);
                p[y * w + x] = (byte) clampByte((int) ((p[y * w + x] & 255) * PAPER / divide));
            }
        }
        return gray;
    }

    // brightest (max) or darkest (min) value in the 3x3 around each pixel
    private static byte[] neighbors(byte[] p, int w, int h, boolean max) {
        byte[] out = new byte[p.length];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int m = max ? 0 : 255;
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        int v = p[Math.min(h - 1, Math.max(0, y + dy)) * w + Math.min(w - 1, Math.max(0, x + dx))] & 255;
                        m = max ? Math.max(m, v) : Math.min(m, v);
                    }
                }
                out[y * w + x] = (byte) m;
            }
        }
        return out;
    }

    // darkest 1% -> black, brightest 1% -> white. at most ~3x more contrast, so a blank bit of
    // page doesnt turn its tiny differences into black blotches
    static BufferedImage stretch(BufferedImage gray) {
        byte[] p = pixels(gray);
        int[] hist = new int[256];
        for (byte v : p) {
            hist[v & 255]++;
        }
        int lo = 0;
        int hi = 255;
        long count = 0;
        for (int i = 0; i < 256; i++) {
            count += hist[i];
            if (count > p.length / 100) {
                lo = i;
                break;
            }
        }
        count = 0;
        for (int i = 255; i >= 0; i--) {
            count += hist[i];
            if (count > p.length / 100) {
                hi = i;
                break;
            }
        }
        if (hi - lo < 10) {
            return gray; // flat picture, nothing to stretch
        }
        lo = Math.max(0, Math.min(lo, hi - MIN_STRETCH_RANGE));
        for (int i = 0; i < p.length; i++) {
            p[i] = (byte) clampByte(((p[i] & 255) - lo) * 255 / (hi - lo));
        }
        return gray;
    }

    private static byte[] pixels(BufferedImage gray) {
        return ((DataBufferByte) gray.getRaster().getDataBuffer()).getData();
    }

    private static int clampByte(int v) {
        return Math.max(0, Math.min(255, v));
    }

    // good words + their boxes (crop px), junk dropped, in reading order. repeats kept, its text to read out
    public synchronized List<WordBox> readWordBoxes(BufferedImage crop) throws TesseractException {
        if (!isReady()) {
            throw new TesseractException("OCR data (eng.traineddata) not found. "
                    + "Run scripts/download_assets.py or set TESSDATA_PREFIX.");
        }
        BufferedImage pre = preprocess(crop);
        double scale = scaleFor(crop);
        List<WordBox> words = ocrWords(pre, PAGE_SEG_MODE, scale);
        if (words.size() < GOOD_WORD_COUNT || meanConfidence(words) < GOOD_MEAN_CONFIDENCE) {
            List<WordBox> sparse = ocrWords(pre, SPARSE_SEG_MODE, scale);
            if (sparse.size() > words.size()
                    || (sparse.size() == words.size() && meanConfidence(sparse) > meanConfidence(words))) {
                words = sparse;
            }
        }
        return readingOrder(words);
    }

    // cleaned words in reading order
    public List<String> readWords(BufferedImage crop) throws TesseractException {
        List<String> out = new ArrayList<>();
        for (WordBox w : readWordBoxes(crop)) {
            out.add(w.text());
        }
        return out;
    }

    static float meanConfidence(List<WordBox> words) {
        float sum = 0;
        for (WordBox w : words) {
            sum += w.confidence();
        }
        return words.isEmpty() ? 0 : sum / words.size();
    }

    private List<WordBox> ocrWords(BufferedImage pre, int pageSegMode, double scale) throws TesseractException {
        tesseract.setPageSegMode(pageSegMode);
        try {
            List<WordBox> raw = new ArrayList<>();
            for (Word w : tesseract.getWords(pre, ITessAPI.TessPageIteratorLevel.RIL_WORD)) {
                Rectangle b = w.getBoundingBox();
                raw.add(new WordBox(w.getText(), new Rectangle((int) (b.x / scale), (int) (b.y / scale),
                        (int) Math.ceil(b.width / scale), (int) Math.ceil(b.height / scale)), w.getConfidence()));
            }
            return filterWords(raw);
        } catch (Error e) {
            // tess4j native code throws Error (invalid memory access) not an exception
            throw new TesseractException("Tesseract failed: " + e.getMessage(), e);
        } finally {
            tesseract.setPageSegMode(PAGE_SEG_MODE);
        }
    }

    // clean each word, drop low confidence junk. repeats stay ("the cat and the dog" is read out whole)
    public static List<WordBox> filterWords(List<WordBox> raw) {
        List<WordBox> out = new ArrayList<>();
        for (WordBox w : raw) {
            for (String word : extractWords(w.text())) {
                float needed = word.length() <= 2 ? MIN_SHORT_CONFIDENCE : MIN_CONFIDENCE;
                if (w.confidence() >= needed) {
                    out.add(new WordBox(word, w.box(), w.confidence(), w.line()));
                }
            }
        }
        return out;
    }

    // each word once (for the word buttons)
    public static List<String> distinctWords(List<WordBox> words) {
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        for (WordBox w : words) {
            if (!containsIgnoreCase(seen, w.text())) {
                seen.add(w.text());
            }
        }
        return new ArrayList<>(seen);
    }

    // top to bottom line by line, left to right in a line.
    // psm 11 gives words in a jumbled order, this puts them back so the text reads right
    public static List<WordBox> readingOrder(List<WordBox> words) {
        List<WordBox> byY = new ArrayList<>(words);
        byY.sort(Comparator.comparingDouble(w -> w.box().getCenterY()));
        List<List<WordBox>> lines = new ArrayList<>();
        double lineY = 0;
        double lineH = 0;
        for (WordBox w : byY) {
            List<WordBox> line = lines.isEmpty() ? null : lines.get(lines.size() - 1);
            // same line if its middle is within ~half a word height of the line's middle
            if (line == null || Math.abs(w.box().getCenterY() - lineY) > Math.max(4, 0.6 * lineH)) {
                line = new ArrayList<>();
                lines.add(line);
                lineY = w.box().getCenterY();
                lineH = w.box().height;
            }
            line.add(w);
        }
        List<WordBox> out = new ArrayList<>();
        for (List<WordBox> line : lines) {
            line.sort(Comparator.comparingInt(w -> w.box().x));
            out.addAll(line);
        }
        return out;
    }

    // the words as 1 string to read out loud
    public static String joinText(List<WordBox> words) {
        StringBuilder sb = new StringBuilder();
        for (WordBox w : words) {
            sb.append(sb.length() == 0 ? "" : " ").append(w.text());
        }
        return sb.toString();
    }

    // same word moved from crop px to frame px
    public static WordBox shift(WordBox w, int dx, int dy) {
        Rectangle b = w.box();
        return new WordBox(w.text(), new Rectangle(b.x + dx, b.y + dy, b.width, b.height), w.confidence(), w.line());
    }

    // the words they circled. nobody circles neatly (12/27 video), so:
    //   a word counts if its middle is inside the box, or a good part of it is covered
    //   circled a block of text (3+ lines) = those lines are read whole, not cut off at both ends
    public static List<WordBox> circledWords(List<WordBox> words, Rectangle circle) {
        Set<WordBox> inside = new HashSet<>();
        Map<Integer, Rectangle> lines = new HashMap<>();
        Set<Integer> touched = new HashSet<>();
        for (WordBox w : words) {
            Rectangle b = w.box();
            Rectangle covered = b.intersection(circle);
            boolean in = circle.contains(b.getCenterX(), b.getCenterY())
                    || !covered.isEmpty() && covered.width * (double) covered.height >= 0.4 * b.width * b.height;
            if (in) {
                inside.add(w);
            }
            if (w.line() >= 0) {
                lines.merge(w.line(), new Rectangle(b), Rectangle::union);
                if (in) {
                    touched.add(w.line());
                }
            }
        }
        List<WordBox> out = new ArrayList<>();
        for (WordBox w : words) {
            boolean wholeLine = false;
            if (touched.size() >= 3 && touched.contains(w.line())) {
                Rectangle line = lines.get(w.line());
                wholeLine = line.intersection(circle).width >= 0.3 * line.width;
            }
            if (wholeLine || inside.contains(w)) {
                out.add(w);
            }
        }
        return out;
    }

    // 1 box around all of them + a bit of space, null if there are none
    public static Rectangle around(List<WordBox> words, int space, int frameWidth, int frameHeight) {
        Rectangle all = null;
        for (WordBox w : words) {
            all = all == null ? new Rectangle(w.box()) : all.union(w.box());
        }
        if (all != null) {
            all.grow(space, space);
            all = all.intersection(new Rectangle(0, 0, frameWidth, frameHeight));
        }
        return all;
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
