import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

/**
 * Draws the chunk-preparation speed chart PNG from the FCR micro benchmark (build/fcr-benchmarks)
 * and the in-game CSV compile averages in docs/measurements.
 */
public final class ChunkChartGen {
    private static final Color BG = new Color(0xf7f9fc);
    private static final Color INK = new Color(0x141c2b);
    private static final Color MUTED = new Color(0x5a6b85);
    private static final Color GRID = new Color(0xdfe6f0);
    private static final Color REF = new Color(0x8fa3bf);
    private static final Color FCR = new Color(0x1fa58a);
    private static final Color ALT = new Color(0xf2a65a);

    public static void main(String[] args) throws Exception {
        String out = args.length > 0 ? args[0] : "docs/measurements/fcr-chunk-speed.png";
        int w = 1100;
        int h = 740;
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

        g.setColor(BG);
        g.fillRect(0, 0, w, h);

        g.setColor(INK);
        g.setFont(new Font("SansSerif", Font.BOLD, 25));
        g.drawString("FCR: how fast a chunk section is prepared", 36, 44);
        g.setColor(MUTED);
        g.setFont(new Font("SansSerif", Font.PLAIN, 14));
        g.drawString("Visibility resolve, queue poll and block entity snapshot are micro benchmarks (identical inputs, output verified equal).", 36, 68);
        g.drawString("In-game compile time comes from the recorded CSVs. PC: 4 logical CPUs, Intel HD Graphics 530, Java 25, Minecraft 26.4.1.", 36, 88);

        // Legend
        g.setFont(new Font("SansSerif", Font.PLAIN, 14));
        g.setColor(REF);
        g.fillRoundRect(720, 34, 16, 12, 3, 3);
        g.setColor(INK);
        g.drawString("Reference (vanilla logic)", 742, 45);
        g.setColor(FCR);
        g.fillRoundRect(950, 34, 16, 12, 3, 3);
        g.setColor(INK);
        g.drawString("FCR", 972, 45);

        // Panel A: visibility resolve, grouped bars (4 densities), micro benchmark.
        drawGroupedPanel(g, 60, 140, 650, 490,
                "A. Section visibility resolve (micro benchmark)", "us per section", 140, 20,
                new String[]{"5% opaque", "20% opaque", "50% opaque", "80% opaque"},
                new double[]{3.630, 130.013, 113.424, 43.884},
                new double[]{0.051, 69.435, 55.429, 14.092},
                new String[]{"71.2x faster", "1.87x faster", "2.05x faster", "3.11x faster"},
                3, 2);

        // Panel B: other chunk-prep steps, micro benchmark (different scale: microseconds per op).
        drawGroupedPanel(g, 720, 165, 1050, 305,
                "B. Other chunk-prep steps (micro benchmark)", "us per operation", 2.5, 0.5,
                new String[]{"Queue poll\nper task", "Block entity snapshot\nper lookup"},
                new double[]{2.028, 0.285},
                new double[]{0.182, 0.084},
                new String[]{"11.2x faster", "3.4x faster"},
                3, 3);

        // Panel C: measured in-game section compile average (CSV).
        drawSinglePanel(g, 720, 470, 1050, 580,
                "C. In-game section compile time (CSV, 25 s run)", "ms per section", 15, 5,
                new String[]{"FCR only\n364 compiles", "No mods\n585 compiles"},
                new double[]{9.747, 12.824},
                new Color[]{FCR, REF}, 2);

        // Notes
        g.setColor(MUTED);
        g.setFont(new Font("SansSerif", Font.PLAIN, 13));
        g.drawString("Panel A and B: median of 5 rounds. Panel A: only 5-80% opaque patterns; FCR uses a bitmask flood fill instead of the vanilla EnumSet/queue flood fill.", 36, h - 52);
        g.drawString("Panel C: one short smoke run per configuration, mixed pause time and different warm-up; it shows what was measured, not a controlled speedup claim.", 36, h - 32);
        g.drawString("Visibility resolve is one step of a section compile; block model/fluid tesselation, lighting and GPU upload dominate the rest.", 36, h - 12);

        g.dispose();
        File file = new File(out);
        if (file.getParentFile() != null) {
            file.getParentFile().mkdirs();
        }
        ImageIO.write(img, "png", file);
        System.out.println("Wrote " + file.getAbsolutePath());
    }

    private static void drawGroupedPanel(Graphics2D g, int x0, int y0, int x1, int y1, String title,
                                         String unit, double yMax, double tick,
                                         String[] groups, double[] refVals, double[] fcrVals,
                                         String[] speedups, int refDecimals, int fcrDecimals) {
        g.setColor(INK);
        g.setFont(new Font("SansSerif", Font.BOLD, 16));
        g.drawString(title, x0 - 12, y0 - 28);

        drawAxes(g, x0, y0, x1, y1, yMax, tick, unit);

        int groupWidth = (x1 - x0) / groups.length;
        int barWidth = Math.min(46, groupWidth / 3);
        for (int i = 0; i < groups.length; i++) {
            int centerX = x0 + groupWidth * i + groupWidth / 2;
            drawBar(g, centerX - barWidth - 3, y1, barWidth, refVals[i], yMax, y0, REF,
                    String.format("%." + refDecimals + "f", refVals[i]), INK);
            drawBar(g, centerX + 3, y1, barWidth, fcrVals[i], yMax, y0, FCR,
                    String.format("%." + fcrDecimals + "f", fcrVals[i]), INK);

            g.setColor(INK);
            g.setFont(new Font("SansSerif", Font.BOLD, 13));
            String[] lines = groups[i].split("\n");
            int y = y1 + 24;
            for (String line : lines) {
                int tw = g.getFontMetrics().stringWidth(line);
                g.drawString(line, centerX - tw / 2, y);
                y += 16;
            }
            g.setColor(new Color(0x1a7f6b));
            g.setFont(new Font("SansSerif", Font.PLAIN, 12));
            int tw = g.getFontMetrics().stringWidth(speedups[i]);
            g.drawString(speedups[i], centerX - tw / 2, y + 4);
        }
    }

    private static void drawSinglePanel(Graphics2D g, int x0, int y0, int x1, int y1, String title,
                                        String unit, double yMax, double tick,
                                        String[] groups, double[] values, Color[] colors, int decimals) {
        g.setColor(INK);
        g.setFont(new Font("SansSerif", Font.BOLD, 16));
        g.drawString(title, x0 - 12, y0 - 28);

        drawAxes(g, x0, y0, x1, y1, yMax, tick, unit);

        int groupWidth = (x1 - x0) / groups.length;
        int barWidth = Math.min(64, groupWidth / 3);
        for (int i = 0; i < groups.length; i++) {
            int centerX = x0 + groupWidth * i + groupWidth / 2;
            drawBar(g, centerX - barWidth / 2, y1, barWidth, values[i], yMax, y0, colors[i],
                    String.format("%." + decimals + "f", values[i]), INK);
            g.setColor(INK);
            g.setFont(new Font("SansSerif", Font.BOLD, 13));
            String[] lines = groups[i].split("\n");
            int y = y1 + 22;
            for (String line : lines) {
                int tw = g.getFontMetrics().stringWidth(line);
                g.drawString(line, centerX - tw / 2, y);
                y += 16;
            }
        }
        // Difference label for panel C, drawn inside the plot area to avoid the title.
        double diff = (values[1] - values[0]) / values[1] * 100.0;
        g.setColor(new Color(0x1a7f6b));
        g.setFont(new Font("SansSerif", Font.PLAIN, 12));
        g.drawString(String.format("%.0f%% lower in this smoke run (not a controlled A/B)", diff), x0, y1 + 68);
    }

    private static void drawAxes(Graphics2D g, int x0, int y0, int x1, int y1, double yMax, double tick, String unit) {
        g.setFont(new Font("SansSerif", Font.PLAIN, 12));
        int steps = (int) Math.round(yMax / tick);
        for (int i = 0; i <= steps; i++) {
            double v = i * tick;
            int y = y1 - (int) Math.round((y1 - y0) * v / yMax);
            g.setColor(GRID);
            g.setStroke(new BasicStroke(1f));
            g.drawLine(x0, y, x1, y);
            g.setColor(MUTED);
            String label = tick < 1 ? String.format("%.1f", v) : String.format("%.0f", v);
            int tw = g.getFontMetrics().stringWidth(label);
            g.drawString(label, x0 - 8 - tw, y + 4);
        }
        g.setColor(INK);
        g.setStroke(new BasicStroke(2f));
        g.drawLine(x0, y0, x0, y1);
        g.drawLine(x0, y1, x1, y1);
        g.setColor(MUTED);
        g.setFont(new Font("SansSerif", Font.PLAIN, 11));
        g.drawString(unit, x0 + 2, y0 - 8);
    }

    private static void drawBar(Graphics2D g, int x, int y1, int width, double value, double yMax, int y0,
                                Color color, String label, Color textColor) {
        int height = (int) Math.round((y1 - y0) * Math.min(value, yMax) / yMax);
        if (height < 2) {
            height = 2;
        }
        int y = y1 - height;
        g.setColor(color);
        g.fillRoundRect(x, y, width, height, 5, 5);
        g.setColor(textColor);
        g.setFont(new Font("SansSerif", Font.BOLD, 12));
        int tw = g.getFontMetrics().stringWidth(label);
        g.drawString(label, x + (width - tw) / 2, Math.max(y0 + 10, y - 4));
    }
}
