package pointandlearn;

import javax.swing.Timer;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

// select flow:
// IDLE -> (select btn or fist then open) -> COUNTDOWN 3 2 1
// -> DRAWING (save fingertip pts) -> PROCESSING (crop + ocr) -> IDLE
// call all of this on swing thread
public class SelectionController {

    public enum State { IDLE, COUNTDOWN, DRAWING, PROCESSING }

    public interface Listener {
        // trail done, crop ready for ocr
        void onSelectionFinished(Rectangle box, BufferedImage crop);

        // didnt work (no hand, box too small etc)
        void onSelectionFailed(String reason);

        // something changed, repaint
        void onRepaint();
    }

    public static final int PADDING = 10;
    public static final int MIN_BOX_WIDTH = 30;
    public static final int MIN_BOX_HEIGHT = 15;

    // gesture = fist for a sec then open hand quick
    private static final long FIST_HOLD_MS = 400;
    private static final long OPEN_WINDOW_MS = 1500;
    private static final long GESTURE_COOLDOWN_MS = 3000;

    private final Listener listener;
    private final ArrayList<Point> trail = new ArrayList<>();
    private final Timer ticker;

    private State state = State.IDLE;
    private long phaseStart;
    private int countdownSeconds = 3;
    private int drawingSeconds = 3;
    private boolean gestureEnabled = true;

    private BufferedImage latestFrame;
    private Rectangle lastBox;

    private long fistStart = -1;
    private long lastFistSeen = -1;
    private long lastGestureTrigger = -GESTURE_COOLDOWN_MS;

    public SelectionController(Listener listener) {
        this.listener = listener;
        this.ticker = new Timer(33, e -> tick());
    }

    // ------------------------------------------------------------------ control

    // start countdown, ignore if already going
    public void start() {
        if (state == State.COUNTDOWN || state == State.DRAWING) {
            return;
        }
        trail.clear();
        lastBox = null;
        state = State.COUNTDOWN;
        phaseStart = System.currentTimeMillis();
        ticker.start();
        listener.onRepaint();
    }

    public void cancel() {
        ticker.stop();
        trail.clear();
        state = State.IDLE;
        listener.onRepaint();
    }

    // ocr done, can select again
    public void finishProcessing() {
        if (state == State.PROCESSING) {
            state = State.IDLE;
        }
    }

    // every frame comes thru here
    public void onFrame(BufferedImage frame, PointResult point) {
        latestFrame = frame;
        if (state == State.DRAWING && point.holding()) {
            trail.add(new Point(point.x(), point.y()));
        } else if (state == State.IDLE && gestureEnabled) {
            checkGesture(point);
        }
    }

    private void tick() {
        long elapsed = System.currentTimeMillis() - phaseStart;
        if (state == State.COUNTDOWN && elapsed >= countdownSeconds * 1000L) {
            state = State.DRAWING;
            phaseStart = System.currentTimeMillis();
        } else if (state == State.DRAWING && elapsed >= drawingSeconds * 1000L) {
            finish();
        }
        listener.onRepaint();
    }

    private void finish() {
        ticker.stop();
        if (latestFrame == null) {
            fail("No camera image yet.");
            return;
        }
        if (trail.isEmpty()) {
            fail("No hand was seen while drawing. Keep your hand in view and point with one finger.");
            return;
        }
        Rectangle box = boundingBox(trail, PADDING, latestFrame.getWidth(), latestFrame.getHeight());
        if (box.width < MIN_BOX_WIDTH || box.height < MIN_BOX_HEIGHT) {
            fail("That selection was too small. Draw a bigger circle or underline around the word.");
            return;
        }
        lastBox = box;
        state = State.PROCESSING;
        listener.onSelectionFinished(box, copy(latestFrame.getSubimage(box.x, box.y, box.width, box.height)));
    }

    private void fail(String reason) {
        state = State.IDLE;
        listener.onSelectionFailed(reason);
    }

    // min/max x y of pts + padding, clamped to frame
    public static Rectangle boundingBox(List<Point> points, int padding, int frameWidth, int frameHeight) {
        int minX = Integer.MAX_VALUE;
        int minY = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int maxY = Integer.MIN_VALUE;
        for (Point p : points) {
            minX = Math.min(minX, p.x);
            minY = Math.min(minY, p.y);
            maxX = Math.max(maxX, p.x);
            maxY = Math.max(maxY, p.y);
        }
        int x1 = clamp(minX - padding, 0, frameWidth);
        int y1 = clamp(minY - padding, 0, frameHeight);
        int x2 = clamp(maxX + padding, 0, frameWidth);
        int y2 = clamp(maxY + padding, 0, frameHeight);
        return new Rectangle(x1, y1, Math.max(0, x2 - x1), Math.max(0, y2 - y1));
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    // getSubimage shares pixels w/ original so copy it
    private static BufferedImage copy(BufferedImage src) {
        BufferedImage out = new BufferedImage(src.getWidth(), src.getHeight(), BufferedImage.TYPE_INT_RGB);
        out.getGraphics().drawImage(src, 0, 0, null);
        return out;
    }

    // ------------------------------------------------------------------ gesture

    // fist then open = select w/o clicking
    private void checkGesture(PointResult point) {
        long now = System.currentTimeMillis();
        int fingers = point.extendedFingerCount();
        if (fingers == 0) {
            if (fistStart < 0) {
                fistStart = now;
            }
            lastFistSeen = now;
        } else if (fingers == 4) {
            boolean heldLongEnough = fistStart >= 0 && lastFistSeen - fistStart >= FIST_HOLD_MS;
            boolean openedSoon = now - lastFistSeen <= OPEN_WINDOW_MS;
            if (heldLongEnough && openedSoon && now - lastGestureTrigger > GESTURE_COOLDOWN_MS) {
                lastGestureTrigger = now;
                fistStart = -1;
                start();
                return;
            }
            fistStart = -1;
        } else if (lastFistSeen >= 0 && now - lastFistSeen > OPEN_WINDOW_MS) {
            fistStart = -1; // fist too long ago, reset
        }
    }

    // ------------------------------------------------------------------ getters for drawing

    public State getState() {
        return state;
    }

    public List<Point> getTrail() {
        return trail;
    }

    public Rectangle getLastBox() {
        return lastBox;
    }

    // 3 2 1
    public int getCountdownNumber() {
        long left = countdownSeconds * 1000L - (System.currentTimeMillis() - phaseStart);
        return (int) Math.max(1, Math.ceil(left / 1000.0));
    }

    // 0 to 1
    public double getDrawingProgress() {
        double p = (System.currentTimeMillis() - phaseStart) / (drawingSeconds * 1000.0);
        return Math.max(0, Math.min(1, p));
    }

    public int getCountdownSeconds() {
        return countdownSeconds;
    }

    public void setCountdownSeconds(int seconds) {
        countdownSeconds = Math.max(1, seconds);
    }

    public int getDrawingSeconds() {
        return drawingSeconds;
    }

    public void setDrawingSeconds(int seconds) {
        drawingSeconds = Math.max(1, seconds);
    }

    public boolean isGestureEnabled() {
        return gestureEnabled;
    }

    public void setGestureEnabled(boolean enabled) {
        gestureEnabled = enabled;
    }
}
