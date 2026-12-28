package pointandlearn;

import java.awt.Point;
import java.util.List;

// where finger points for 1 frame
// x y = smoothed fingertip (frame px), holding = hand in view + tracked
// drawing = that hand is pointing. false = its the one holding the page, or a fist (12/27 video)
// knuckle null if no hand, landmarks = all 21 pts for skeleton
// hand = number of the drawing hand, other number = another hand draws now. 0 = dont know
public record PointResult(int x, int y, boolean holding, boolean drawing, Point knuckle, List<Point> landmarks,
                          int hand) {

    public PointResult(int x, int y, boolean holding, boolean drawing, Point knuckle, List<Point> landmarks) {
        this(x, y, holding, drawing, knuckle, landmarks, 0);
    }

    public PointResult(int x, int y, boolean holding, Point knuckle, List<Point> landmarks) {
        this(x, y, holding, holding, knuckle, landmarks);
    }

    // mediapipe landmark ids
    public static final int WRIST = 0;
    private static final int[][] FINGERS = {
            // tip, middle joint. index middle ring pinky, no thumb
            {8, 6}, {12, 10}, {16, 14}, {20, 18}
    };

    public static PointResult noHand() {
        return new PointResult(-1, -1, false, false, null, List.of());
    }

    public boolean hasLandmarks() {
        return landmarks.size() >= 21;
    }

    // count fingers sticking out (no thumb). tip way farther from wrist than joint = out
    // 0 fist, 4 open hand, -1 no hand
    public int extendedFingerCount() {
        if (!hasLandmarks()) {
            return -1;
        }
        Point wrist = landmarks.get(WRIST);
        int count = 0;
        for (int[] finger : FINGERS) {
            double tip = wrist.distance(landmarks.get(finger[0]));
            double joint = wrist.distance(landmarks.get(finger[1]));
            if (tip > joint * 1.15) {
                count++;
            }
        }
        return count;
    }
}
