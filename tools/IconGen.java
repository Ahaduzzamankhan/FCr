import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

/** Renders the 128x128 mod icon PNG from the same simple 2D design as assets/fcr/icon.svg. */
public final class IconGen {
    public static void main(String[] args) throws Exception {
        String out = args.length > 0 ? args[0] : "src/main/resources/assets/fcr/icon.png";
        int s = 128;
        BufferedImage image = new BufferedImage(s, s, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);

        g.setColor(new Color(0x141c2b));
        g.fill(new RoundRectangle2D.Double(4, 4, 120, 120, 22, 22));
        g.setColor(new Color(0x2b3a55));
        g.setStroke(new BasicStroke(4f));
        g.draw(new RoundRectangle2D.Double(4, 4, 120, 120, 22, 22));

        Color[] tiles = {new Color(0x3fa7d6), new Color(0x63c7ef), new Color(0x2d86b0), new Color(0x3fa7d6)};
        int[] xs = {22, 62, 22, 62};
        int[] ys = {30, 30, 70, 70};
        for (int i = 0; i < 4; i++) {
            g.setColor(tiles[i]);
            g.fillRect(xs[i], ys[i], 38, 38);
        }
        g.setColor(new Color(0x141c2b));
        g.setStroke(new BasicStroke(3f));
        for (int x : new int[]{41, 62, 81}) {
            g.draw(new Line2D.Double(x, 30, x, 108));
        }
        g.draw(new Line2D.Double(22, 49, 100, 49));
        g.draw(new Line2D.Double(22, 70, 100, 70));

        g.setColor(new Color(0x9fe8ff));
        g.setStroke(new BasicStroke(5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.draw(new Line2D.Double(108, 24, 118, 14));
        g.draw(new Line2D.Double(112, 38, 122, 38));

        Path2D bolt = new Path2D.Double();
        bolt.moveTo(72, 22);
        bolt.lineTo(48, 68);
        bolt.lineTo(62, 68);
        bolt.lineTo(54, 106);
        bolt.lineTo(88, 54);
        bolt.lineTo(72, 54);
        bolt.lineTo(82, 22);
        bolt.closePath();
        g.setColor(new Color(0xffd23f));
        g.fill(bolt);
        g.setColor(new Color(0x141c2b));
        g.setStroke(new BasicStroke(4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.draw(bolt);
        g.dispose();

        File file = new File(out);
        if (file.getParentFile() != null) {
            file.getParentFile().mkdirs();
        }
        ImageIO.write(image, "png", file);
        System.out.println("Wrote " + file.getAbsolutePath());
    }
}
