package pointandlearn;

import com.google.gson.Gson;
import com.google.gson.JsonSyntaxException;
import com.google.gson.annotations.SerializedName;

import javax.imageio.ImageIO;
import java.awt.Point;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.TimeUnit;

// starts app.py w/ ProcessBuilder, reads json lines on bg thread
// each line -> image + PointResult. fingertip avg over last 5 (queue) so less jitter
public class PythonBridge implements AutoCloseable {

    public static final int SMOOTHING_WINDOW = 5;
    private static final double JUMP = 200; // px between 2 frames, no finger is that fast

    // runs on reader thread NOT swing thread
    public interface Listener {
        void onFrame(BufferedImage frame, PointResult point);

        void onMessage(String message, boolean error);
    }

    // 1 json line, gson fills it
    static class TrackerMessage {
        String type;
        String message;
        @SerializedName("hand_found")
        boolean handFound;
        Boolean drawing; // null = helper didnt say, then any hand counts
        int hand;        // number of the drawing hand
        double[] tip;
        double[] knuckle;
        double[][] landmarks;
        int width;
        int height;
        double fps;
        String frame;
    }

    private final File projectDir;
    private final List<String> helperArgs;
    private final Listener listener;
    private final Gson gson = new Gson();
    private final ArrayDeque<Point> recentTips = new ArrayDeque<>();
    private boolean wasDrawing = true;
    private int lastHand;

    private volatile Process process;
    private volatile boolean running;
    private volatile double fps;

    public PythonBridge(File projectDir, List<String> helperArgs, Listener listener) {
        this.projectDir = projectDir;
        this.helperArgs = List.copyOf(helperArgs);
        this.listener = listener;
    }

    public synchronized void start() throws IOException {
        if (running) {
            return;
        }
        File script = new File(projectDir, "vision_tracker/app.py");
        if (!script.isFile()) {
            throw new IOException("Can't find " + script.getAbsolutePath());
        }
        List<String> command = new ArrayList<>();
        command.add(findPython(projectDir));
        command.add("-u"); // unbuffered so lines come right away
        command.add(script.getAbsolutePath());
        command.addAll(helperArgs);

        ProcessBuilder pb = new ProcessBuilder(command).directory(projectDir);
        pb.environment().put("PYTHONUNBUFFERED", "1");
        try {
            process = pb.start();
        } catch (IOException e) {
            AppLog.error("couldnt start python: " + String.join(" ", command), e);
            throw new IOException("Couldn't start Python (" + command.get(0) + "). Is Python installed? "
                    + e.getMessage(), e);
        }
        AppLog.info("started helper: " + String.join(" ", command));
        running = true;
        recentTips.clear();

        Process started = process;
        Thread reader = new Thread(() -> readLoop(started), "python-stdout");
        reader.setDaemon(true);
        reader.start();

        // gotta read stderr too or pipe fills up and python freezes mid print
        Thread errors = new Thread(() -> drainStderr(started), "python-stderr");
        errors.setDaemon(true);
        errors.start();
    }

    public double getFps() {
        return fps;
    }

    public boolean isRunning() {
        return running && process != null && process.isAlive();
    }

    private void readLoop(Process p) {
        try (BufferedReader in = new BufferedReader(
                new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8), 1 << 16)) {
            String line;
            while (running && p == process && (line = in.readLine()) != null) {
                handleLine(line);
            }
        } catch (IOException e) {
            if (running && p == process) {
                AppLog.error("lost connection to helper", e);
                listener.onMessage("Lost connection to the vision helper: " + e.getMessage(), true);
            }
        }
        // only complain if its still the current process, not one we closed
        if (running && p == process) {
            running = false;
            String code = "";
            try {
                if (p.waitFor(2, TimeUnit.SECONDS)) {
                    code = " (exit code " + p.exitValue() + ")";
                }
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            listener.onMessage("Vision helper stopped" + code + ". Details in logs/pointandlearn.log", true);
        }
    }

    private void drainStderr(Process p) {
        try (BufferedReader err = new BufferedReader(
                new InputStreamReader(p.getErrorStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = err.readLine()) != null) {
                AppLog.warn("[python] " + line); // python tracebacks end up here
            }
        } catch (IOException ignored) {
            // done
        }
    }

    void handleLine(String line) {
        if (line.isEmpty() || line.charAt(0) != '{') {
            AppLog.warn("[python stdout, not json] " + line);
            return;
        }
        TrackerMessage msg;
        try {
            msg = gson.fromJson(line, TrackerMessage.class);
        } catch (JsonSyntaxException e) {
            AppLog.warn("bad json from helper, skipped: " + e.getMessage());
            return;
        }
        if (msg == null || msg.type == null) {
            return;
        }
        switch (msg.type) {
            case "frame" -> handleFrame(msg);
            case "status" -> listener.onMessage(msg.message, false);
            case "error" -> listener.onMessage(msg.message, true);
            default -> { /* ignore unknown */ }
        }
    }

    private void handleFrame(TrackerMessage msg) {
        BufferedImage image;
        try {
            byte[] jpeg = Base64.getDecoder().decode(msg.frame == null ? "" : msg.frame);
            image = ImageIO.read(new ByteArrayInputStream(jpeg));
        } catch (IllegalArgumentException | IOException e) {
            return; // bad frame skip
        }
        if (image == null) {
            return;
        }
        fps = msg.fps;
        listener.onFrame(image, toPointResult(msg));
    }

    // msg -> smoothed PointResult
    PointResult toPointResult(TrackerMessage msg) {
        if (!msg.handFound || msg.tip == null || msg.tip.length < 2) {
            recentTips.clear(); // dont avg old hand into new one
            return PointResult.noHand();
        }
        boolean drawing = msg.drawing == null || msg.drawing;
        Point tip = new Point((int) Math.round(msg.tip[0]), (int) Math.round(msg.tip[1]));
        // other hand now, or it jumped = start over, or the avg draws a line between the 2 spots
        if (drawing != wasDrawing || msg.hand != lastHand || !recentTips.isEmpty() && recentTips.getLast().distance(tip) > JUMP) {
            recentTips.clear();
        }
        wasDrawing = drawing;
        lastHand = msg.hand;
        recentTips.addLast(tip);
        while (recentTips.size() > SMOOTHING_WINDOW) {
            recentTips.removeFirst();
        }
        long sumX = 0;
        long sumY = 0;
        for (Point p : recentTips) {
            sumX += p.x;
            sumY += p.y;
        }
        int x = (int) (sumX / recentTips.size());
        int y = (int) (sumY / recentTips.size());

        Point knuckle = msg.knuckle == null || msg.knuckle.length < 2 ? null
                : new Point((int) Math.round(msg.knuckle[0]), (int) Math.round(msg.knuckle[1]));
        List<Point> landmarks = new ArrayList<>();
        if (msg.landmarks != null) {
            for (double[] lm : msg.landmarks) {
                landmarks.add(new Point((int) Math.round(lm[0]), (int) Math.round(lm[1])));
            }
        }
        return new PointResult(x, y, true, drawing, knuckle, List.copyOf(landmarks), msg.hand);
    }

    // env var, then venv, then python on PATH
    static String findPython(File projectDir) {
        String env = System.getenv("POINTLEARN_PYTHON");
        if (env != null && !env.isBlank()) {
            return env;
        }
        File winVenv = new File(projectDir, "vision_tracker/.venv/Scripts/python.exe");
        if (winVenv.isFile()) {
            return winVenv.getAbsolutePath();
        }
        File unixVenv = new File(projectDir, "vision_tracker/.venv/bin/python");
        if (unixVenv.isFile()) {
            return unixVenv.getAbsolutePath();
        }
        boolean windows = System.getProperty("os.name", "").toLowerCase().contains("win");
        return windows ? "python" : "python3";
    }

    // closing stdin makes app.py quit itself, destroy is backup
    @Override
    public synchronized void close() {
        running = false;
        if (process == null) {
            return;
        }
        try {
            process.getOutputStream().close();
            if (!process.waitFor(1500, TimeUnit.MILLISECONDS)) {
                process.destroy();
                if (!process.waitFor(1500, TimeUnit.MILLISECONDS)) {
                    process.destroyForcibly();
                }
            }
        } catch (IOException | InterruptedException e) {
            process.destroyForcibly();
        }
        process = null;
    }
}
