package pointandlearn;

import net.sourceforge.tess4j.Tesseract;
import net.sourceforge.tess4j.TesseractException;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

// ocr on the selected box w/ tess4j
// needs eng.traineddata, checks ./tessdata, TESSDATA_PREFIX, normal install spots
public class TextReader {

    // psm 6 = one block of text
    public static final int PAGE_SEG_MODE = 6;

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
        int w = crop.getWidth() * 2;
        int h = crop.getHeight() * 2;
        BufferedImage gray = new BufferedImage(w, h, BufferedImage.TYPE_BYTE_GRAY);
        Graphics2D g = gray.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.drawImage(crop, 0, 0, w, h, null);
        g.dispose();
        return gray;
    }

    // raw ocr text
    public synchronized String readRaw(BufferedImage crop) throws TesseractException {
        if (!isReady()) {
            throw new TesseractException("OCR data (eng.traineddata) not found. "
                    + "Run scripts/download_assets.py or set TESSDATA_PREFIX.");
        }
        try {
            return tesseract.doOCR(preprocess(crop));
        } catch (Error e) {
            // tess4j native code throws Error (invalid memory access) not an exception
            throw new TesseractException("Tesseract failed: " + e.getMessage(), e);
        }
    }

    // cleaned words, no dupes, in order
    public List<String> readWords(BufferedImage crop) throws TesseractException {
        return extractWords(readRaw(crop));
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
