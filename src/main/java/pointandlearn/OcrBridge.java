package pointandlearn;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonSyntaxException;

import javax.imageio.ImageIO;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

// starts ocr.py (reads handwriting too), 1 picture out = 1 json line back
// own process so the camera doesnt freeze while it reads
// not installed / broke -> read() gives null and the app uses tesseract
public class OcrBridge implements AutoCloseable {

    private static final int LOAD_SECONDS = 20; // model loading, slow on an old laptop
    private static final int READ_SECONDS = 15;

    // 1 json line, gson fills it
    static class OcrMessage {
        String type;
        String message;
        int id;
        int ms;
        List<OcrWord> words;
    }

    static class OcrWord {
        String text;
        int x;
        int y;
        int w;
        int h;
        float confidence;
        int line = -1;
    }

    private final File projectDir;
    private final Consumer<String> onProblem;
    private final Gson gson = new Gson();
    private final BlockingQueue<OcrMessage> answers = new LinkedBlockingQueue<>();

    private volatile Process process;
    private volatile CompletableFuture<Boolean> ready = CompletableFuture.completedFuture(false);
    private int lastId;

    public OcrBridge(File projectDir, Consumer<String> onProblem) {
        this.projectDir = projectDir;
        this.onProblem = onProblem;
    }

    public synchronized void start() {
        File script = new File(projectDir, "vision_tracker/ocr.py");
        ProcessBuilder pb = new ProcessBuilder(PythonBridge.findPython(projectDir), "-u", script.getAbsolutePath())
                .directory(projectDir);
        CompletableFuture<Boolean> loading = new CompletableFuture<>();
        ready = loading;
        try {
            Process p = pb.start();
            process = p;
            daemon("ocr-stdout", () -> readLoop(p, loading));
            daemon("ocr-stderr", () -> drainStderr(p));
        } catch (IOException e) {
            loading.complete(false);
            AppLog.error("couldnt start ocr.py", e);
            onProblem.accept("Better text reader didn't start: " + e.getMessage());
        }
    }

    // words in crop px, in reading order. null = reader not there, empty = no text in the picture
    public synchronized List<TextReader.WordBox> read(BufferedImage image) {
        try {
            if (!ready.get(LOAD_SECONDS, TimeUnit.SECONDS)) {
                return null;
            }
            int id = ++lastId;
            answers.clear();
            JsonObject msg = new JsonObject();
            msg.addProperty("id", id);
            msg.addProperty("image", encode(image));
            OutputStream out = process.getOutputStream();
            out.write((gson.toJson(msg) + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(READ_SECONDS);
            while (process.isAlive() || !answers.isEmpty()) {
                OcrMessage a = answers.poll(200, TimeUnit.MILLISECONDS);
                if (a != null && a.id == id) { // other id = late answer to an old picture
                    return "words".equals(a.type) ? toWordBoxes(a) : null;
                }
                if (System.nanoTime() > end) {
                    AppLog.warn("ocr.py took too long");
                    return null;
                }
            }
            AppLog.warn("ocr.py stopped while reading");
        } catch (TimeoutException e) {
            AppLog.warn("ocr.py still loading");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            AppLog.error("ocr.py failed", e);
        }
        return null;
    }

    static List<TextReader.WordBox> toWordBoxes(OcrMessage msg) {
        List<TextReader.WordBox> out = new ArrayList<>();
        if (msg.words != null) {
            for (OcrWord w : msg.words) {
                out.add(new TextReader.WordBox(w.text, new Rectangle(w.x, w.y, w.w, w.h), w.confidence, w.line));
            }
        }
        return TextReader.filterWords(out);
    }

    // png not jpg, dont blur the letters a 2nd time
    private static String encode(BufferedImage image) throws IOException {
        BufferedImage rgb = new BufferedImage(image.getWidth(), image.getHeight(), BufferedImage.TYPE_INT_RGB);
        rgb.createGraphics().drawImage(image, 0, 0, null);
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(rgb, "png", png);
        return Base64.getEncoder().encodeToString(png.toByteArray());
    }

    private void readLoop(Process p, CompletableFuture<Boolean> loading) {
        try (BufferedReader in = new BufferedReader(
                new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = in.readLine()) != null) {
                OcrMessage msg = parse(line);
                if (msg == null || msg.type == null) {
                    continue;
                }
                switch (msg.type) {
                    case "ready" -> {
                        AppLog.info("[ocr.py] " + msg.message);
                        loading.complete(true);
                    }
                    case "error" -> {
                        AppLog.warn("[ocr.py] " + msg.message);
                        loading.complete(false);
                        onProblem.accept(msg.message);
                    }
                    default -> answers.add(msg);
                }
            }
        } catch (IOException e) {
            AppLog.warn("lost ocr.py: " + e.getMessage());
        }
        loading.complete(false); // died before it was ready
    }

    OcrMessage parse(String line) {
        try {
            return line.startsWith("{") ? gson.fromJson(line, OcrMessage.class) : null;
        } catch (JsonSyntaxException e) {
            AppLog.warn("bad json from ocr.py, skipped: " + e.getMessage());
            return null;
        }
    }

    private static void drainStderr(Process p) {
        try (BufferedReader err = new BufferedReader(
                new InputStreamReader(p.getErrorStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = err.readLine()) != null) {
                AppLog.warn("[ocr.py] " + line);
            }
        } catch (IOException ignored) {
            // done
        }
    }

    private static void daemon(String name, Runnable job) {
        Thread t = new Thread(job, name);
        t.setDaemon(true);
        t.start();
    }

    // closing stdin ends ocr.py, destroy is backup. not synchronized so it doesnt wait for a read
    @Override
    public void close() {
        Process p = process;
        if (p == null) {
            return;
        }
        try {
            p.getOutputStream().close();
            if (!p.waitFor(1, TimeUnit.SECONDS)) {
                p.destroyForcibly();
            }
        } catch (IOException | InterruptedException e) {
            p.destroyForcibly();
        }
    }
}
