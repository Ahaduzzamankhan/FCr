import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

/** Draws the FCR comparison chart PNG from the in-game benchmark runs in docs/BENCHMARKS.md. */
public final class ChartGen {
    private static final String[] NAMES = {"Sodium + FCR", "FCR only", "No mods"};
    private static final double[] AVG_FPS = {76.3, 57.0, 60.0};
    private static final double[] LOW_1PCT = {10.4, 5.6, 5.1};
    private static final double[] FRAME_MS = {15.59, 21.78, 22.78};

    public static void main(String[] args) throws Exception {
        String out = args.length > 0 ? args[0] : "docs/measurements/fcr-comparison.png";
        int w = 1000;
        int h = 560;
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

        g.setColor(new Color(0xf7f9fc));
        g.fillRect(0, 0, w, h);

        g.setColor(new Color(0x141c2b));
        g.setFont(new Font("SansSerif", Font.BOLD, 26));
        g.drawString("FCR in-game benchmark: 25 s recording, render distance 5", 40, 48);
        g.setColor(new Color(0x5a6b85));
        g.setFont(new Font("SansSerif", Font.PLAIN, 15));
        g.drawString("Intel HD Graphics 530, Java 25, Minecraft 26.4.1. Same copied world. Short smoke runs, not a controlled A/B.", 40, 74);

        // Legend
        Color avgColor = new Color(0x3fa7d6);
        Color lowColor = new Color(0xffb347);
        g.setFont(new Font("SansSerif", Font.PLAIN, 14));
        g.setColor(avgColor);
        g.fillRoundRect(40, 92, 18, 12, 3, 3);
        g.setColor(new Color(0x141c2b));
        g.drawString("Mean window FPS", 64, 103);
        g.setColor(lowColor);
        g.fillRoundRect(200, 92, 18, 12, 3, 3);
        g.setColor(new Color(0x141c2b));
        g.drawString("Mean 1% low FPS", 224, 103);

        int left = 90;
        int right = w - 50;
        int top = 140;
        int bottom = h - 130;
        double maxFps = 90.0;

        // Axes and grid
        g.setStroke(new BasicStroke(1f));
        g.setFont(new Font("SansSerif", Font.PLAIN, 13));
        for (int v = 0; v <= 90; v += 15) {
            int y = bottom - (int) Math.round((bottom - top) * v / maxFps);
            g.setColor(new Color(0xdfe6f0));
            g.drawLine(left, y, right, y);
            g.setColor(new Color(0x5a6b85));
            String label = Integer.toString(v);
            int tw = g.getFontMetrics().stringWidth(label);
            g.drawString(label, left - 12 - tw, y + 4);
        }
        g.setColor(new Color(0x141c2b));
        g.setStroke(new BasicStroke(2f));
        g.drawLine(left, top, left, bottom);
        g.drawLine(left, bottom, right, bottom);

        int groupWidth = (right - left) / NAMES.length;
        int barWidth = 64;
        for (int i = 0; i < NAMES.length; i++) {
            int centerX = left + groupWidth * i + groupWidth / 2;
            drawBar(g, centerX - barWidth - 8, bottom, barWidth, AVG_FPS[i], maxFps, top, avgColor,
                    String.format("%.1f", AVG_FPS[i]));
            drawBar(g, centerX + 8, bottom, barWidth, LOW_1PCT[i], maxFps, top, lowColor,
                    String.format("%.1f", LOW_1PCT[i]));

            g.setColor(new Color(0x141c2b));
            g.setFont(new Font("SansSerif", Font.BOLD, 16));
            String name = NAMES[i];
            int nw = g.getFontMetrics().stringWidth(name);
            g.drawString(name, centerX - nw / 2, bottom + 30);
            g.setColor(new Color(0x5a6b85));
            g.setFont(new Font("SansSerif", Font.PLAIN, 13));
            String detail = String.format("avg frame %.2f ms", FRAME_MS[i]);
            int dw = g.getFontMetrics().stringWidth(detail);
            g.drawString(detail, centerX - dw / 2, bottom + 52);
        }

        g.setColor(new Color(0x5a6b85));
        g.setFont(new Font("SansSerif", Font.PLAIN, 13));
        g.drawString("Notes: the game window was paused for part of each run; chunk warm-up differs between runs. Values match docs/BENCHMARKS.md.", 40, h - 34);
        g.drawString("No FPS gain is claimed from these runs. Only the Sodium + FCR run had Sodium mods; 'no mods' had FCR optimizations switched off.", 40, h - 16);

        g.dispose();
        File file = new File(out);
        if (file.getParentFile() != null) {
            file.getParentFile().mkdirs();
        }
        ImageIO.write(img, "png", file);
        System.out.println("Wrote " + file.getAbsolutePath());
    }

    private static void drawBar(Graphics2D g, int x, int bottom, int width, double value, double max, int top,
                                Color color, String label) {
        int height = (int) Math.round((bottom - top) * Math.min(value, max) / max);
        int y = bottom - height;
        g.setColor(color);
        g.fillRoundRect(x, y, width, height, 6, 6);
        g.setColor(new Color(0x141c2b));
        g.setFont(new Font("SansSerif", Font.BOLD, 14));
        int tw = g.getFontMetrics().stringWidth(label);
        g.drawString(label, x + (width - tw) / 2, y - 7);
    }
}
