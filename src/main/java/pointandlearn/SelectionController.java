package pointandlearn;

import javax.swing.Timer;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

// select flow:
// IDLE -> (Start btn / space / say "start" / fist then open) -> COUNTDOWN 3 2 1
// -> DRAWING (save fingertip pts) -> (HAND_AWAY) -> PROCESSING (crop + ocr) -> IDLE
// DRAWING ends by itself (12/27 video: 1 hand holds the page, the other one draws, so theres no hand
// left for the End button. pulling the drawing hand away to press it ruined the drawing):
//   circle closed, finger held still, or the hand went away. see whyDone()
//   End / space / "end" still work (max MAX_DRAWING_SECONDS), gesture start = drawingSeconds
// HAND_AWAY = circle is done but the hand still covers the text, wait till its gone, then take the picture
// what they did is worked out from the trail at the end:
//   finger went around something = CIRCLED, read everything inside
//   finger rested                = POINTED, read the word just above it
//   hand never seen              = WHOLE_VIEW, read everything the camera sees
// (12/20 test: moving the hand into place got counted as a huge "circle" every time, so a
//  circle now has to really close + pointing is where the finger rested)
// call all of this on swing thread
public class SelectionController {

    public enum State { IDLE, COUNTDOWN, DRAWING, HAND_AWAY, PROCESSING }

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

        // got the circle, but the hand is still in front of the text
        default void onHandAwayPlease() {
        }

        // why the drawing ended by itself, for the log
        default void onFinishedByItself(String why) {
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
    // not closed but most of the way around, at least this big = counts as a circle too
    public static final double OPEN_LOOP_MIN_SIZE = 0.08;
    // closed + at least this big = stops by itself. smaller ones still count when the hand goes away
    public static final double CLOSED_MIN_SIZE = 0.12;
    // ending by itself
    public static final long REST_DONE_MS = 1500;      // finger held still
    // it was there before "go" and never moved: maybe its the hand holding the thing, the other one needs time
    public static final long REST_FROM_START_MS = 3000;
    public static final long LOOP_DONE_MS = 700;       // after the circle closed
    private static final long POINT_AFTER_CIRCLE_MS = 1000;
    public static final long HAND_GONE_MS = 1500;      // drew something, then the hand went away
    private static final long HAND_LOST_LONG_MS = 5000;
    public static final long NEVER_SEEN_MS = 8000;     // no hand at all, read everything
    // waiting for the hand to get out of the way
    private static final long AWAY_MS = 500;
    private static final double COVERING_HAND = 0.2; // smaller = just fingertips holding the page edge
    private static final long AWAY_LIMIT_MS = 3000;
    // safety stop if End never comes
    public static final int MAX_DRAWING_SECONDS = 20;
    // trail this flat = underlined, the words are up to UNDERLINE_ABOVE over the line
    private static final double FLAT_HEIGHT = 0.07;
    private static final double UNDERLINE_ABOVE = 0.09;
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
    private boolean endsByItself = true;
    private long loopClosedAt = -1;
    private int trailHand;                // which hand drew the trail
    private double restProgress;          // 0-1, how long the finger has been still (for the ring)
    private Shape waitingShape;           // HAND_AWAY: what they circled
    private Rectangle waitingBox;
    private int lastCountdownNumber;

    private static final long SHARPEST_OF_MS = 400;

    private record Shot(BufferedImage frame, long time) {
    }

    private final ArrayDeque<Shot> recent = new ArrayDeque<>();

    // null = dont know yet (just started)
    private Boolean handVisible;
    private long lastHandSeen;
    private long lastDrawingHand;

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
        recent.clear();
        loopClosedAt = -1;
        restProgress = 0;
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
        if (state == State.HAND_AWAY) {
            deliver(waitingShape, waitingBox); // dont want to wait
            return true;
        }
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
        lastBox = null;
        recent.clear();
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
        long time = System.currentTimeMillis();
        if (point.drawing() || state == State.HAND_AWAY && covers(point, waitingBox, frame.getWidth())) {
            lastDrawingHand = time;
        }
        if (state != State.IDLE && state != State.PROCESSING) {
            if (recent.isEmpty() || time - recent.getLast().time() >= 50) {
                recent.addLast(new Shot(frame, time));
            }
            while (time - recent.getFirst().time() > SHARPEST_OF_MS) {
                recent.removeFirst();
            }
        }
        if (state == State.COUNTDOWN || state == State.DRAWING) {
            trackHand(point.drawing());
        }
        if (state == State.DRAWING && point.drawing()) {
            if (point.hand() != trailHand) { // another hand took over, the old line isnt part of it (12/27)
                trail.clear();
                trailTimes.clear();
                loopClosedAt = -1;
                trailHand = point.hand();
            }
            trail.add(new Point(point.x(), point.y()));
            trailTimes.add(System.currentTimeMillis());
        } else if (state == State.IDLE && gestureEnabled) {
            checkGesture(point);
        }
    }

    // a hand that isnt pointing any more but still in front of the text
    private static boolean covers(PointResult point, Rectangle box, int frameWidth) {
        if (!point.hasLandmarks()) {
            return false;
        }
        Rectangle hand = boundingBox(point.landmarks(), 0, Integer.MAX_VALUE, Integer.MAX_VALUE);
        return Math.max(hand.width, hand.height) >= COVERING_HAND * frameWidth && hand.intersects(box);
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
        } else if (state == State.DRAWING) {
            String why = endsByItself ? whyDone() : null;
            if (why != null) {
                listener.onFinishedByItself(why);
                finish();
            } else if (elapsed >= drawingLimitSeconds() * 1000L) {
                finish();
            }
        } else if (state == State.HAND_AWAY) {
            boolean away = System.currentTimeMillis() - lastDrawingHand >= AWAY_MS;
            if (away || elapsed >= AWAY_LIMIT_MS) {
                deliver(waitingShape, waitingBox);
            }
        }
        listener.onRepaint();
    }

    // is the drawing done? null = no, else the reason
    private String whyDone() {
        long now = System.currentTimeMillis();
        if (trail.isEmpty()) {
            return now - phaseStart >= NEVER_SEEN_MS ? "no hand seen" : null;
        }
        if (latestFrame == null) {
            return null;
        }
        int w = latestFrame.getWidth();
        long still = restingTime(trail, trailTimes, DWELL_RADIUS * w);
        long unseen = now - trailTimes.get(trailTimes.size() - 1);
        long enough = REST_DONE_MS;
        if (trailTimes.get(0) - phaseStart < DWELL_MS
                && still == trailTimes.get(trailTimes.size() - 1) - trailTimes.get(0)) {
            enough = REST_FROM_START_MS;
        }
        restProgress = unseen > HAND_LOST_MS || still < DWELL_MS ? 0 : Math.min(1, still / (double) enough);
        if (loopClosedAt < 0 && isClosedCircle(trail, w)) {
            loopClosedAt = now;
        }
        if (loopClosedAt >= 0 && now - loopClosedAt >= LOOP_DONE_MS) {
            return "circle closed";
        }
        if (still >= enough) {
            return "finger held still";
        }
        // only a tiny bit drawn so far = the camera lost the hand for a moment, give it time to come back
        return unseen >= (drewSomething() ? HAND_GONE_MS : HAND_LOST_LONG_MS) ? "hand went away" : null;
    }

    // a circle, a stop under a word, or at least a real stroke
    private boolean drewSomething() {
        int w = latestFrame.getWidth();
        return lastRest(trail, trailTimes, DWELL_MS, DWELL_RADIUS * w) != null
                || classify(trail, trailTimes, w, latestFrame.getHeight(), true).kind() == Kind.CIRCLED;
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
        restProgress = 0;
        if (trail.isEmpty()) {
            // no hand = read whatever the camera sees, better than nothing for someone who cant aim
            BufferedImage frame = copy(latestFrame);
            lastBox = new Rectangle(0, 0, w, h);
            state = State.PROCESSING;
            listener.onSelectionFinished(new Selection(lastBox, frame, new Point(w / 2, h / 2), Kind.WHOLE_VIEW, frame));
            return;
        }
        long now = System.currentTimeMillis();
        boolean handGone = now - lastDrawingHand >= AWAY_MS;
        Shape shape = classify(trail, trailTimes, w, h, handGone);
        Rectangle box = shape.kind() == Kind.CIRCLED
                ? boundingBox(trail.subList(shape.from(), shape.to() + 1), PADDING, w, h)
                : pointingBox(shape.aim(), w, h);
        if (shape.kind() == Kind.CIRCLED && box.height < FLAT_HEIGHT * h) {
            // a line under some words, not around them. the words are above it
            int up = (int) (UNDERLINE_ABOVE * h);
            box = new Rectangle(box.x, Math.max(0, box.y - up), box.width, box.height + Math.min(box.y, up));
        }
        if (box.width < MIN_BOX_WIDTH || box.height < MIN_BOX_HEIGHT) {
            fail("Your finger was at the very edge of the picture. Move the page toward the middle and try again.");
            return;
        }
        lastBox = box;
        if (shape.kind() == Kind.CIRCLED && !handGone) {
            waitingShape = shape;
            waitingBox = box;
            phaseStart = now;
            state = State.HAND_AWAY;
            ticker.start();
            listener.onHandAwayPlease();
            return;
        }
        deliver(shape, box);
    }

    // take the picture + hand it over to be read
    private void deliver(Shape shape, Rectangle box) {
        ticker.stop();
        BufferedImage frame = copy(sharpest(box));
        recent.clear();
        state = State.PROCESSING;
        Point target = new Point(shape.aim().x - box.x, shape.aim().y - box.y);
        listener.onSelectionFinished(new Selection(box,
                frame.getSubimage(box.x, box.y, box.width, box.height), target, shape.kind(), frame));
    }

    // the page shakes a bit in the hand, so some frames are blurry. sharp letters = big steps between pixels
    private BufferedImage sharpest(Rectangle box) {
        BufferedImage best = latestFrame;
        double most = sharpness(latestFrame, box);
        for (Shot shot : recent) {
            double s = sharpness(shot.frame(), box);
            if (s > most) {
                most = s;
                best = shot.frame();
            }
        }
        return best;
    }

    static double sharpness(BufferedImage frame, Rectangle box) {
        Rectangle area = box.intersection(new Rectangle(0, 0, frame.getWidth() - 2, frame.getHeight()));
        long steps = 0;
        int n = 1;
        for (int y = area.y; y < area.y + area.height; y += 3) {
            for (int x = area.x; x < area.x + area.width; x += 2) {
                int a = frame.getRGB(x, y) >> 8 & 255; // green is close enough to gray
                int b = frame.getRGB(x + 2, y) >> 8 & 255;
                steps += (long) (a - b) * (a - b);
                n++;
            }
        }
        return steps / (double) n;
    }

    // what the trail was: aim = fingertip (pointed) or loop middle, from..to = the loop's pts
    record Shape(Kind kind, Point aim, int from, int to) {
    }

    // hand still there: circle if the trail went around something, else pointed where it rested / is now
    static Shape classify(List<Point> pts, List<Long> times, int frameWidth, int frameHeight) {
        return classify(pts, times, frameWidth, frameHeight, false);
    }

    // handGone = the hand left before this, so the end of the trail is just it leaving
    static Shape classify(List<Point> pts, List<Long> times, int frameWidth, int frameHeight, boolean handGone) {
        int[] rest = lastRest(pts, times, DWELL_MS, DWELL_RADIUS * frameWidth);
        Point restAt = rest == null ? null : middle(pts, rest[0], rest[1]);
        int[] loop = findLoop(pts, frameWidth);
        if (loop != null) {
            Rectangle loopBox = boundingBox(pts.subList(loop[0], loop[1] + 1), 0, frameWidth, frameHeight);
            int grow = (int) (DWELL_RADIUS * frameWidth);
            loopBox.grow(grow, grow);
            // circled, then moved away and held still till the end = they pointed after all.
            // a short stop on the way doesnt count (12/27 video)
            boolean pointedAfter = rest != null && rest[0] >= loop[1] && !loopBox.contains(restAt)
                    && times.get(rest[1]) - times.get(rest[0]) >= POINT_AFTER_CIRCLE_MS
                    && times.get(times.size() - 1) - times.get(rest[1]) < POINT_AFTER_CIRCLE_MS;
            if (!pointedAfter) {
                return new Shape(Kind.CIRCLED, new Point((int) loopBox.getCenterX(), (int) loopBox.getCenterY()),
                        loop[0], loop[1]);
            }
        }
        if (restAt != null) {
            return new Shape(Kind.POINTED, restAt, rest[0], rest[1]);
        }
        if (handGone) {
            // never stopped and never went all the way around: take everything they drew over
            int to = withoutLeaving(pts, times, frameWidth);
            Rectangle all = boundingBox(pts.subList(0, to + 1), 0, frameWidth, frameHeight);
            if (Math.max(all.width, all.height) >= 0.1 * frameWidth) {
                return new Shape(Kind.CIRCLED, new Point((int) all.getCenterX(), (int) all.getCenterY()), 0, to);
            }
        }
        return new Shape(Kind.POINTED, averageOfLast(pts, 5), pts.size() - 1, pts.size() - 1);
    }

    // last time the finger rested: {from, to}, or null. not only at the very end,
    // the hand has to leave after pointing (12/27 video)
    static int[] lastRest(List<Point> pts, List<Long> times, long dwellMs, double radius) {
        for (int to = pts.size() - 1; to >= 0; to--) {
            int from = restStart(pts, times, to, radius);
            if (times.get(to) - times.get(from) >= dwellMs) {
                return new int[]{from, to};
            }
        }
        return null;
    }

    // how long the finger has been still at the end of the trail, ms
    static long restingTime(List<Point> pts, List<Long> times, double radius) {
        int last = pts.size() - 1;
        return last < 0 ? 0 : times.get(last) - times.get(restStart(pts, times, last, radius));
    }

    // first pt of the still part that ends at "to". stops where the camera lost the hand,
    // the time it was gone isnt holding still (12/27: ended as soon as the hand came back)
    private static int restStart(List<Point> pts, List<Long> times, int to, double radius) {
        Point end = average(pts, Math.max(0, to - 4), to);
        int from = to;
        while (from > 0 && pts.get(from - 1).distance(end) <= radius
                && times.get(from) - times.get(from - 1) <= HAND_LOST_MS) {
            from--;
        }
        return from;
    }

    // last pt before the hand rushed off (faster than a picture width per second, at most the last second)
    static int withoutLeaving(List<Point> pts, List<Long> times, int frameWidth) {
        int to = pts.size() - 1;
        long end = times.get(to);
        while (to > 0 && end - times.get(to) < 1000) {
            long ms = Math.max(1, times.get(to) - times.get(to - 1));
            if (pts.get(to).distance(pts.get(to - 1)) / ms * 1000 < frameWidth) {
                break;
            }
            to--;
        }
        return Math.max(to, Math.min(1, pts.size() - 1));
    }

    // the best loop in the trail: {from, to} index, or null. a loop = path comes back near where it
    // started, is long enough + goes around something (overshooting + coming back isnt a circle)
    // best = the one with the most inside. it used to be the latest one, but thats often just
    // the hand leaving (12/27 video: box was a flat strip over the ceiling)
    static int[] findLoop(List<Point> pts, int frameWidth) {
        int n = pts.size();
        if (n < 8) {
            return null;
        }
        double minSize = LOOP_MIN_SIZE * frameWidth;
        double close = LOOP_CLOSE * frameWidth;
        double[] along = new double[n]; // path length from the start
        double[] cross = new double[n]; // shoelace sum from the start, so the area of from..to is quick
        for (int i = 1; i < n; i++) {
            Point a = pts.get(i - 1);
            Point b = pts.get(i);
            along[i] = along[i - 1] + b.distance(a);
            cross[i] = cross[i - 1] + (double) a.x * b.y - (double) b.x * a.y;
        }
        int[] best = null;
        double bestScore = 0;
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
                double width = maxX - minX;
                double height = maxY - minY;
                if (to - from < 6 || width < minSize || height < minSize) {
                    continue;
                }
                double area = Math.abs(cross[to] - cross[from] + (double) end.x * p.y - (double) p.x * end.y) / 2;
                double filled = area / (width * height); // circle ~0.8, there-and-back line ~0
                double path = (along[to] - along[from]) / (width + height); // circle ~1.57, flat oval ~1.6
                double gap = p.distance(end);
                double size = Math.max(width, height);
                double score = 0;
                // big loops can have a bigger gap, nobody closes a circle perfectly
                if (gap <= Math.max(close, 0.35 * size) && path >= 1.3 && filled >= 0.3) {
                    score = area * Math.min(1, filled);
                } else if (size >= OPEN_LOOP_MIN_SIZE * frameWidth && gap <= 0.8 * size
                        && path >= 1.15 && filled >= 0.4) {
                    score = 0.5 * area * Math.min(1, filled); // most of the way around
                }
                // without this a circle with a piece missing beats the finished one (smaller box = "fuller")
                score *= 1 - 0.5 * Math.min(1, gap / size);
                if (score > bestScore) {
                    bestScore = score;
                    best = new int[]{from, to};
                }
            }
        }
        return best;
    }

    // surely a finished circle (to stop by itself): ends right where it started + isnt just a small turn
    static boolean isClosedCircle(List<Point> pts, int frameWidth) {
        int[] loop = findLoop(pts, frameWidth);
        if (loop == null) {
            return false;
        }
        Rectangle box = boundingBox(pts.subList(loop[0], loop[1] + 1), 0, Integer.MAX_VALUE, Integer.MAX_VALUE);
        double size = Math.max(box.width, box.height);
        double gap = pts.get(loop[0]).distance(pts.get(loop[1]));
        return size >= CLOSED_MIN_SIZE * frameWidth && gap <= Math.max(0.04 * frameWidth, 0.15 * size);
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
        return average(points, Math.max(0, points.size() - count), points.size() - 1);
    }

    // median, so the finger still coming in or already leaving doesnt pull it away from the word
    private static Point middle(List<Point> points, int from, int to) {
        List<Point> part = points.subList(from, to + 1);
        int half = part.size() / 2;
        return new Point(part.stream().mapToInt(p -> p.x).sorted().toArray()[half],
                part.stream().mapToInt(p -> p.y).sorted().toArray()[half]);
    }

    private static Point average(List<Point> points, int from, int to) {
        long sx = 0;
        long sy = 0;
        for (int i = from; i <= to; i++) {
            sx += points.get(i).x;
            sy += points.get(i).y;
        }
        int n = Math.max(1, to - from + 1);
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

    // the words turned out to be a bit wider than what they drew, show that box
    public void setLastBox(Rectangle box) {
        lastBox = box;
        listener.onRepaint();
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

    // 0-1, how long the finger has been held still. 1 = it reads the word
    public double getRestProgress() {
        return restProgress;
    }

    public boolean isEndsByItself() {
        return endsByItself;
    }

    // off = only End / space / "end" (or the time limit) stops the drawing
    public void setEndsByItself(boolean on) {
        endsByItself = on;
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
