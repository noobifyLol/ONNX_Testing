package pointandlearn;

import javax.swing.Timer;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

// select flow:
// IDLE -> (Start btn / space / say "start" / fist then open) -> COUNTDOWN 3 2 1
// -> DRAWING (save fingertip pts) -> PROCESSING (crop + ocr) -> IDLE
// DRAWING ends when they press End / space / say "end" (max MAX_DRAWING_SECONDS),
// or after drawingSeconds when the gesture started it
// what they did is worked out from the trail at the end:
//   finger closed a loop       = CIRCLED, read everything inside
//   finger rested at the end   = POINTED, read the word just above it
//   hand never seen            = WHOLE_VIEW, read everything the camera sees
// (12/20 test: moving the hand into place got counted as a huge "circle" every time, so a
//  circle now has to really close + pointing is where the finger rested)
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

    public enum Kind { POINTED, CIRCLED, WHOLE_VIEW }

    // box = crop area in frame px, target = where they pointed (crop px), frame = whole picture
    // (to look wider if theres nothing in the box)
    public record Selection(Rectangle box, BufferedImage crop, Point target, Kind kind, BufferedImage frame) {
        public boolean pointed() {
            return kind == Kind.POINTED;
        }

        public Point targetInFrame() {
            return new Point(box.x + target.x, box.y + target.y);
        }
    }

    public static final int PADDING = 10;
    public static final int MIN_BOX_WIDTH = 30;
    public static final int MIN_BOX_HEIGHT = 15;
    // sizes are parts of the frame width/height so 640x480 and 1280x720 act the same
    // area read when pointing: word is above the fingertip
    public static final double POINT_HALF_WIDTH = 0.22;
    public static final double POINT_ABOVE = 0.22;
    public static final double POINT_BELOW = 0.03;
    // pointing = finger stayed inside this circle for DWELL_MS at the end
    public static final double DWELL_RADIUS = 0.04;
    public static final long DWELL_MS = 500;
    // circle = trail comes back near where the loop started, and the loop is at least this big
    public static final double LOOP_CLOSE = 0.06;
    public static final double LOOP_MIN_SIZE = 0.04;
    // safety stop if End never comes
    public static final int MAX_DRAWING_SECONDS = 20;
    // no hand this long = lost (1 missed frame isnt lost)
    private static final long HAND_LOST_MS = 600;

    // gesture = fist for a sec then open hand quick
    private static final long FIST_HOLD_MS = 400;
    private static final long OPEN_WINDOW_MS = 1500;
    private static final long GESTURE_COOLDOWN_MS = 3000;

    private final Listener listener;
    private final ArrayList<Point> trail = new ArrayList<>();
    private final ArrayList<Long> trailTimes = new ArrayList<>();
    private final Timer ticker;

    private State state = State.IDLE;
    private long phaseStart;
    private int countdownSeconds = 3;
    private int drawingSeconds = 3;
    private boolean gestureEnabled = true;
    private boolean waitForEnd;           // this selection waits for End
    private boolean gestureWaitsForEnd;   // voice on: a gesture start waits for "end" too
    private int lastCountdownNumber;

    // null = dont know yet (just started)
    private Boolean handVisible;
    private long lastHandSeen;

    private BufferedImage latestFrame;
    private Rectangle lastBox;
    private List<Rectangle> highlights = List.of();

    private long fistStart = -1;
    private long lastFistSeen = -1;
    private long lastGestureTrigger = -GESTURE_COOLDOWN_MS;

    public SelectionController(Listener listener) {
        this.listener = listener;
        this.ticker = new Timer(33, e -> tick());
    }

    // ------------------------------------------------------------------ control

    // gesture start: ends by itself after drawingSeconds (or on "end" w/ voice on)
    public void start() {
        start(gestureWaitsForEnd);
    }

    // start countdown, ignore if already going. waitForEnd = drawing goes on until End
    public void start(boolean waitUntilEnd) {
        if (state != State.IDLE) {
            return;
        }
        waitForEnd = waitUntilEnd;
        trail.clear();
        trailTimes.clear();
        lastBox = null;
        highlights = List.of();
        state = State.COUNTDOWN;
        phaseStart = System.currentTimeMillis();
        lastCountdownNumber = countdownSeconds;
        handVisible = null;
        lastHandSeen = phaseStart;
        ticker.start();
        listener.onCountdownNumber(countdownSeconds);
        listener.onRepaint();
    }

    // End btn / space / "end": stop drawing now. false = wasnt drawing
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
        trailTimes.clear();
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
            trailTimes.add(System.currentTimeMillis());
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
        int w = latestFrame.getWidth();
        int h = latestFrame.getHeight();
        BufferedImage frame = copy(latestFrame);
        if (trail.isEmpty()) {
            // no hand = read whatever the camera sees, better than nothing for someone who cant aim
            lastBox = new Rectangle(0, 0, w, h);
            state = State.PROCESSING;
            listener.onSelectionFinished(new Selection(lastBox, frame, new Point(w / 2, h / 2), Kind.WHOLE_VIEW, frame));
            return;
        }
        Shape shape = classify(trail, trailTimes, w, h);
        Rectangle box = shape.kind() == Kind.CIRCLED
                ? boundingBox(trail.subList(shape.from(), shape.to() + 1), PADDING, w, h)
                : pointingBox(shape.aim(), w, h);
        if (box.width < MIN_BOX_WIDTH || box.height < MIN_BOX_HEIGHT) {
            fail("Your finger was at the very edge of the picture. Move the page toward the middle and try again.");
            return;
        }
        lastBox = box;
        state = State.PROCESSING;
        Point target = new Point(shape.aim().x - box.x, shape.aim().y - box.y);
        listener.onSelectionFinished(new Selection(box,
                frame.getSubimage(box.x, box.y, box.width, box.height), target, shape.kind(), frame));
    }

    // what the trail was: aim = fingertip (pointed) or loop middle, from..to = the loop's pts
    record Shape(Kind kind, Point aim, int from, int to) {
    }

    // circle if the trail closed a loop (and they didnt then go point somewhere else), else pointed
    static Shape classify(List<Point> pts, List<Long> times, int frameWidth, int frameHeight) {
        Point rest = restingPoint(pts, times, DWELL_MS, DWELL_RADIUS * frameWidth);
        int[] loop = findLoop(pts, frameWidth);
        if (loop != null) {
            Rectangle loopBox = boundingBox(pts.subList(loop[0], loop[1] + 1), 0, frameWidth, frameHeight);
            int grow = (int) (DWELL_RADIUS * frameWidth);
            loopBox.grow(grow, grow);
            // circled, then moved away and held still = they pointed after all
            if (rest == null || loopBox.contains(rest)) {
                return new Shape(Kind.CIRCLED, new Point((int) loopBox.getCenterX(), (int) loopBox.getCenterY()),
                        loop[0], loop[1]);
            }
        }
        Point aim = rest != null ? rest : averageOfLast(pts, 5);
        return new Shape(Kind.POINTED, aim, pts.size() - 1, pts.size() - 1);
    }

    // where the finger rested for the last dwellMs (all pts that long inside radius), null if it was moving
    static Point restingPoint(List<Point> pts, List<Long> times, long dwellMs, double radius) {
        if (pts.isEmpty()) {
            return null;
        }
        long endTime = times.get(times.size() - 1);
        Point last = averageOfLast(pts, 5);
        int i = pts.size() - 1;
        long sx = 0;
        long sy = 0;
        int n = 0;
        for (; i >= 0; i--) {
            if (pts.get(i).distance(last) > radius) {
                break;
            }
            sx += pts.get(i).x;
            sy += pts.get(i).y;
            n++;
        }
        if (n == 0 || endTime - times.get(i + 1) < dwellMs) {
            return null;
        }
        return new Point((int) (sx / n), (int) (sy / n));
    }

    // latest loop in the trail: {from, to} index, or null. a loop = path comes back near where it
    // started, is long enough + goes around something (overshooting + coming back isnt a circle)
    static int[] findLoop(List<Point> pts, int frameWidth) {
        int n = pts.size();
        if (n < 8) {
            return null;
        }
        double minSize = LOOP_MIN_SIZE * frameWidth;
        double close = LOOP_CLOSE * frameWidth;
        double[] along = new double[n]; // path length from the start
        for (int i = 1; i < n; i++) {
            along[i] = along[i - 1] + pts.get(i).distance(pts.get(i - 1));
        }
        for (int to = n - 1; to >= 7; to--) {
            Point end = pts.get(to);
            int minX = end.x;
            int maxX = end.x;
            int minY = end.y;
            int maxY = end.y;
            for (int from = to - 1; from >= 0; from--) {
                Point p = pts.get(from);
                minX = Math.min(minX, p.x);
                maxX = Math.max(maxX, p.x);
                minY = Math.min(minY, p.y);
                maxY = Math.max(maxY, p.y);
                int width = maxX - minX;
                int height = maxY - minY;
                if (to - from < 6 || width < minSize || height < minSize) {
                    continue;
                }
                // big loops can have a bigger gap, nobody closes a circle perfectly
                double gapAllowed = Math.max(close, 0.35 * Math.max(width, height));
                // path around >= ~1.3x (w + h): a flat oval round a word is ~1.6x, a circle ~1.57x
                if (p.distance(end) <= gapAllowed && along[to] - along[from] >= 1.3 * (width + height)
                        && enclosedArea(pts, from, to) >= 0.3 * width * height) {
                    return new int[]{from, to};
                }
            }
        }
        return null;
    }

    // area inside the path from..to (shoelace formula, path closed w/ a straight line).
    // a circle fills ~80% of its box, a there-and-back line ~0%
    static double enclosedArea(List<Point> pts, int from, int to) {
        double twice = 0;
        for (int i = from; i <= to; i++) {
            Point a = pts.get(i);
            Point b = pts.get(i == to ? from : i + 1);
            twice += (double) a.x * b.y - (double) b.x * a.y;
        }
        return Math.abs(twice) / 2;
    }

    // pointing: the word is just above the fingertip, so read a wide strip above it
    public static Rectangle pointingBox(Point tip, int frameWidth, int frameHeight) {
        int halfWidth = (int) Math.round(POINT_HALF_WIDTH * frameWidth);
        int above = (int) Math.round(POINT_ABOVE * frameHeight);
        int below = (int) Math.round(POINT_BELOW * frameHeight);
        int x1 = clamp(tip.x - halfWidth, 0, frameWidth);
        int y1 = clamp(tip.y - above, 0, frameHeight);
        int x2 = clamp(tip.x + halfWidth, 0, frameWidth);
        int y2 = clamp(tip.y + below, 0, frameHeight);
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

    // boxes of the words that got read, shown on the camera picture
    public List<Rectangle> getHighlights() {
        return highlights;
    }

    public void setHighlights(List<Rectangle> boxes) {
        highlights = List.copyOf(boxes);
        listener.onRepaint();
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

    // this selection goes on until End
    public boolean isWaitingForEnd() {
        return waitForEnd;
    }

    // voice on: a gesture start waits for "end" too
    public void setGestureWaitsForEnd(boolean wait) {
        gestureWaitsForEnd = wait;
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
