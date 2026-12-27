package pointandlearn;

import javax.swing.JPanel;
import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.geom.Arc2D;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.util.List;

// camera view w/ graphics2d. frame, hand skeleton, fingertip, countdown, trail, box
public class CameraPanel extends JPanel {

    // which landmarks connect (mediapipe layout)
    private static final int[][] BONES = {
            {0, 1}, {1, 2}, {2, 3}, {3, 4},          // thumb
            {0, 5}, {5, 6}, {6, 7}, {7, 8},          // index
            {5, 9}, {9, 10}, {10, 11}, {11, 12},     // middle
            {9, 13}, {13, 14}, {14, 15}, {15, 16},   // ring
            {13, 17}, {17, 18}, {18, 19}, {19, 20},  // pinky
            {0, 17}                                  // palm
    };

    private static final Color ACCENT = new Color(0, 200, 255);
    private static final Color TRAIL = new Color(255, 200, 0);
    private static final Color BOX = new Color(80, 230, 120);

    private final SelectionController selection;
    private BufferedImage frame;
    private PointResult point = PointResult.noHand();
    private String overlayMessage = "Starting camera...";

    public CameraPanel(SelectionController selection) {
        this.selection = selection;
        setBackground(new Color(24, 24, 28));
        setPreferredSize(new Dimension(800, 600));
    }

    public void setFrame(BufferedImage frame, PointResult point) {
        this.frame = frame;
        this.point = point;
        this.overlayMessage = null;
        repaint();
    }

    // text in middle when no image (errors etc)
    public void setOverlayMessage(String message) {
        this.overlayMessage = message;
        repaint();
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        super.paintComponent(graphics);
        Graphics2D g = (Graphics2D) graphics.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);

        if (frame == null) {
            drawCenteredText(g, overlayMessage == null ? "No camera image" : overlayMessage, 18f, Color.LIGHT_GRAY);
            g.dispose();
            return;
        }

        // fit frame in panel, keep aspect ratio
        double scale = Math.min(getWidth() / (double) frame.getWidth(), getHeight() / (double) frame.getHeight());
        double offX = (getWidth() - frame.getWidth() * scale) / 2;
        double offY = (getHeight() - frame.getHeight() * scale) / 2;
        AffineTransform screen = g.getTransform();
        g.translate(offX, offY);
        g.scale(scale, scale);

        // now drawing in frame px, same as python coords
        g.drawImage(frame, 0, 0, null);
        float px = (float) (1 / scale); // 1 screen px in frame units
        drawHand(g, px);
        drawTrailAndBox(g, px);

        g.setTransform(screen);
        drawStateOverlay(g);
        if (overlayMessage != null) {
            drawCenteredText(g, overlayMessage, 18f, Color.WHITE);
        }
        g.dispose();
    }

    private void drawHand(Graphics2D g, float px) {
        List<Point> lm = point.landmarks();
        // the hand that holds the page: only a thin gray skeleton, so you see which hand its following
        boolean draws = point.drawing();
        if (point.hasLandmarks()) {
            g.setStroke(new BasicStroke((draws ? 3 : 1.5f) * px, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.setColor(new Color(255, 255, 255, draws ? 170 : 90));
            for (int[] bone : BONES) {
                Point a = lm.get(bone[0]);
                Point b = lm.get(bone[1]);
                g.drawLine(a.x, a.y, b.x, b.y);
            }
            g.setColor(draws ? ACCENT : new Color(190, 190, 190, 120));
            for (Point p : lm) {
                fillCircle(g, p.x, p.y, (draws ? 4 : 2.5f) * px);
            }
        }
        if (draws) {
            g.setColor(TRAIL);
            fillCircle(g, point.x(), point.y(), 9 * px);
            g.setColor(Color.BLACK);
            g.setStroke(new BasicStroke(2 * px));
            g.drawOval(Math.round(point.x() - 9 * px), Math.round(point.y() - 9 * px),
                    Math.round(18 * px), Math.round(18 * px));
            // ring fills up while the finger is held still, full = it reads the word
            double still = selection.getState() == SelectionController.State.DRAWING ? selection.getRestProgress() : 0;
            if (still > 0) {
                g.setColor(BOX);
                g.setStroke(new BasicStroke(6 * px, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(new Arc2D.Double(point.x() - 24 * px, point.y() - 24 * px, 48 * px, 48 * px,
                        90, -360 * still, Arc2D.OPEN));
            }
        }
    }

    private void drawTrailAndBox(Graphics2D g, float px) {
        List<Point> trail = selection.getTrail();
        if (trail.size() > 1) {
            Path2D path = new Path2D.Float();
            path.moveTo(trail.get(0).x, trail.get(0).y);
            for (int i = 1; i < trail.size(); i++) {
                path.lineTo(trail.get(i).x, trail.get(i).y);
            }
            g.setColor(TRAIL);
            g.setStroke(new BasicStroke(5 * px, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.draw(path);
        }
        Rectangle box = selection.getLastBox();
        if (box != null) {
            g.setColor(new Color(80, 230, 120, 35));
            g.fill(box);
            g.setColor(new Color(80, 230, 120, 160));
            g.setStroke(new BasicStroke(2 * px));
            g.draw(box);
        }
        // the words that got read out
        g.setColor(BOX);
        g.setStroke(new BasicStroke(3 * px));
        for (Rectangle word : selection.getHighlights()) {
            g.drawRect(word.x - 2, word.y - 2, word.width + 4, word.height + 4);
        }
    }

    private void drawStateOverlay(Graphics2D g) {
        switch (selection.getState()) {
            case COUNTDOWN -> {
                // dim + big number
                g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.35f));
                g.setColor(Color.BLACK);
                g.fillRect(0, 0, getWidth(), getHeight());
                g.setComposite(AlphaComposite.SrcOver);
                drawCenteredText(g, String.valueOf(selection.getCountdownNumber()),
                        Math.min(getWidth(), getHeight()) / 3f, Color.WHITE);
                drawBanner(g, "Get ready to point at a word...");
            }
            case DRAWING -> {
                drawBanner(g, selection.isWaitingForEnd() && !selection.isEndsByItself()
                        ? "Point under a word (or circle text), then press Space"
                        : "Hold your finger under a word, or circle some text");
                int barWidth = (int) (getWidth() * (1 - selection.getDrawingProgress()));
                g.setColor(TRAIL);
                g.fillRect(0, getHeight() - 8, barWidth, 8);
            }
            case HAND_AWAY -> drawBanner(g, "Got it! Take your hand away");
            case PROCESSING -> drawBanner(g, "Reading text...");
            default -> drawHint(g, "Press Space (or say \"start\") to read something");
        }
    }

    // small text at the bottom when nothing is going on
    private void drawHint(Graphics2D g, String text) {
        g.setFont(getFont().deriveFont(Font.BOLD, 14f));
        FontMetrics fm = g.getFontMetrics();
        int w = fm.stringWidth(text) + 20;
        int x = (getWidth() - w) / 2;
        int y = getHeight() - fm.getHeight() - 22;
        g.setColor(new Color(0, 0, 0, 120));
        g.fillRoundRect(x, y, w, fm.getHeight() + 8, 12, 12);
        g.setColor(new Color(255, 255, 255, 220));
        g.drawString(text, x + 10, y + 4 + fm.getAscent());
    }

    private void drawBanner(Graphics2D g, String text) {
        g.setFont(getFont().deriveFont(Font.BOLD, 18f));
        FontMetrics fm = g.getFontMetrics();
        int w = fm.stringWidth(text) + 30;
        int x = (getWidth() - w) / 2;
        g.setColor(new Color(0, 0, 0, 160));
        g.fillRoundRect(x, 14, w, fm.getHeight() + 12, 16, 16);
        g.setColor(Color.WHITE);
        g.drawString(text, x + 15, 20 + fm.getAscent());
    }

    private void drawCenteredText(Graphics2D g, String text, float size, Color color) {
        g.setFont(getFont().deriveFont(Font.BOLD, size));
        FontMetrics fm = g.getFontMetrics();
        int x = (getWidth() - fm.stringWidth(text)) / 2;
        int y = (getHeight() - fm.getHeight()) / 2 + fm.getAscent();
        g.setColor(new Color(0, 0, 0, 140));
        g.drawString(text, x + 3, y + 3);
        g.setColor(color);
        g.drawString(text, x, y);
    }

    private static void fillCircle(Graphics2D g, double x, double y, double r) {
        g.fill(new java.awt.geom.Ellipse2D.Double(x - r, y - r, r * 2, r * 2));
    }
}
