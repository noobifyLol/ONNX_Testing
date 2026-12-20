package pointandlearn;

import javax.swing.Timer;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

// select flow:
// IDLE -> (say "start", select btn or fist then open) -> COUNTDOWN 3 2 1
// -> DRAWING (save fingertip pts) -> PROCESSING (crop + ocr) -> IDLE
// DRAWING ends after drawingSeconds, or w/ voice on when they say "end" (max MAX_DRAWING_SECONDS)
// circle = crop the box around the trail. finger barely moved = they pointed, crop the area above it
// call all of this on swing thread
public class SelectionController {

    public enum State { IDLE, COUNTDOWN, DRAWING, PROCESSING }

    public interface Listener {
        // trail done, crop ready for ocr
        void onSelectionFinished(Selection selection);

        // didnt work (no hand etc)
        void onSelectionFailed(String reason);

        // something changed, repaint
        void onRepaint();

        // 3, 2, 1 (so it can be said out loud)
        default void onCountdownNumber(int number) {
        }

        default void onDrawingStarted() {
        }

        // camera started / stopped seeing the hand during countdown or drawing
        default void onHandFound() {
        }

        default void onHandLost() {
        }
    }

    // box = crop area in frame px, target = where they pointed (in crop px), pointed = no circle
    public record Selection(Rectangle box, BufferedImage crop, Point target, boolean pointed) {
    }

    public static final int PADDING = 10;
    public static final int MIN_BOX_WIDTH = 30;
    public static final int MIN_BOX_HEIGHT = 15;
    // trail smaller than this = pointing not circling
    public static final int POINT_MAX_SIZE = 60;
    // area read when pointing: word is above the fingertip
    public static final int POINT_HALF_WIDTH = 150;
    public static final int POINT_ABOVE = 110;
    public static final int POINT_BELOW = 15;
    // safety stop if "end" never gets heard
    public static final int MAX_DRAWING_SECONDS = 20;
    // no hand this long = lost (1 missed frame isnt lost)
    private static final long HAND_LOST_MS = 600;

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
    private boolean waitForEnd;
    private int lastCountdownNumber;

    // null = dont know yet (just started)
    private Boolean handVisible;
    private long lastHandSeen;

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
        lastCountdownNumber = countdownSeconds;
        handVisible = null;
        lastHandSeen = phaseStart;
        ticker.start();
        listener.onCountdownNumber(countdownSeconds);
        listener.onRepaint();
    }

    // voice "end": stop drawing now. false = wasnt drawing
    public boolean finishDrawing() {
        if (state != State.DRAWING) {
            return false;
        }
        finish();
        listener.onRepaint();
        return true;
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
        if (state == State.COUNTDOWN || state == State.DRAWING) {
            trackHand(point.holding());
        }
        if (state == State.DRAWING && point.holding()) {
            trail.add(new Point(point.x(), point.y()));
        } else if (state == State.IDLE && gestureEnabled) {
            checkGesture(point);
        }
    }

    // tell the listener when the hand shows up / goes away
    private void trackHand(boolean seen) {
        long now = System.currentTimeMillis();
        if (seen) {
            lastHandSeen = now;
            if (!Boolean.TRUE.equals(handVisible)) {
                handVisible = true;
                listener.onHandFound();
            }
        } else if (!Boolean.FALSE.equals(handVisible) && now - lastHandSeen > HAND_LOST_MS) {
            handVisible = false;
            listener.onHandLost();
        }
    }

    private void tick() {
        long elapsed = System.currentTimeMillis() - phaseStart;
        if (state == State.COUNTDOWN) {
            if (elapsed >= countdownSeconds * 1000L) {
                state = State.DRAWING;
                phaseStart = System.currentTimeMillis();
                listener.onDrawingStarted();
            } else if (getCountdownNumber() != lastCountdownNumber) {
                lastCountdownNumber = getCountdownNumber();
                listener.onCountdownNumber(lastCountdownNumber);
            }
        } else if (state == State.DRAWING && elapsed >= drawingLimitSeconds() * 1000L) {
            finish();
        }
        listener.onRepaint();
    }

    private int drawingLimitSeconds() {
        return waitForEnd ? MAX_DRAWING_SECONDS : drawingSeconds;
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
        int w = latestFrame.getWidth();
        int h = latestFrame.getHeight();
        Rectangle trailBox = boundingBox(trail, 0, w, h);
        boolean pointed = trailBox.width <= POINT_MAX_SIZE && trailBox.height <= POINT_MAX_SIZE;
        Point aim = pointed ? averageOfLast(trail, 5) : new Point((int) trailBox.getCenterX(), (int) trailBox.getCenterY());
        Rectangle box = pointed ? pointingBox(aim, w, h) : boundingBox(trail, PADDING, w, h);
        if (box.width < MIN_BOX_WIDTH || box.height < MIN_BOX_HEIGHT) {
            fail("Your finger was at the very edge of the picture. Move the page toward the middle and try again.");
            return;
        }
        lastBox = box;
        state = State.PROCESSING;
        Point target = new Point(aim.x - box.x, aim.y - box.y);
        listener.onSelectionFinished(new Selection(box,
                copy(latestFrame.getSubimage(box.x, box.y, box.width, box.height)), target, pointed));
    }

    // pointing: the word is just above the fingertip, so read a wide strip above it
    public static Rectangle pointingBox(Point tip, int frameWidth, int frameHeight) {
        int x1 = clamp(tip.x - POINT_HALF_WIDTH, 0, frameWidth);
        int y1 = clamp(tip.y - POINT_ABOVE, 0, frameHeight);
        int x2 = clamp(tip.x + POINT_HALF_WIDTH, 0, frameWidth);
        int y2 = clamp(tip.y + POINT_BELOW, 0, frameHeight);
        return new Rectangle(x1, y1, Math.max(0, x2 - x1), Math.max(0, y2 - y1));
    }

    // where the finger ended up, avg of last few pts so 1 shaky frame doesnt matter
    static Point averageOfLast(List<Point> points, int count) {
        int from = Math.max(0, points.size() - count);
        long sx = 0;
        long sy = 0;
        for (int i = from; i < points.size(); i++) {
            sx += points.get(i).x;
            sy += points.get(i).y;
        }
        int n = Math.max(1, points.size() - from);
        return new Point((int) (sx / n), (int) (sy / n));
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
        double p = (System.currentTimeMillis() - phaseStart) / (drawingLimitSeconds() * 1000.0);
        return Math.max(0, Math.min(1, p));
    }

    // voice on: drawing waits for "end"
    public boolean isWaitingForEnd() {
        return waitForEnd;
    }

    public void setWaitForEnd(boolean wait) {
        waitForEnd = wait;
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
