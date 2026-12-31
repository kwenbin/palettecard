import com.dsh.palettecard.PaletteExtractor;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.List;
import java.util.Locale;

/**
 * 在桌面生成和 Android CardRenderer 相同构图的色卡预览图。
 * 它只用于开发时检查效果，不参与 APK 构建。
 *
 * 用法：java CardPreview <图片> <输出.jpg>
 */
public final class CardPreview {

    private static final Color HEX_TEXT_COLOR = new Color(0x8C, 0x80, 0x76);

    private CardPreview() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("Usage: CardPreview <input image> <output jpg>");
            System.exit(2);
        }
        BufferedImage original = ImageIO.read(new File(args[0]));
        if (original == null) {
            System.err.println("Unsupported image: " + args[0]);
            System.exit(1);
        }

        int analysisSide = 256;
        float analysisScale = Math.min(1f,
                analysisSide / (float) Math.max(original.getWidth(), original.getHeight()));
        int analysisWidth = Math.max(1, Math.round(original.getWidth() * analysisScale));
        int analysisHeight = Math.max(1, Math.round(original.getHeight() * analysisScale));
        BufferedImage analysis = new BufferedImage(
                analysisWidth, analysisHeight, BufferedImage.TYPE_INT_ARGB);
        Graphics2D analysisGraphics = analysis.createGraphics();
        analysisGraphics.setRenderingHint(
                RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        analysisGraphics.drawImage(original, 0, 0, analysisWidth, analysisHeight, null);
        analysisGraphics.dispose();
        int[] pixels = analysis.getRGB(
                0, 0, analysisWidth, analysisHeight, null, 0, analysisWidth);
        List<PaletteExtractor.Swatch> swatches =
                PaletteExtractor.extract(pixels, analysisWidth, analysisHeight, 6);
        int[] colors = new int[swatches.size()];
        System.out.println("Palette:");
        for (int i = 0; i < swatches.size(); i++) {
            colors[i] = swatches.get(i).color;
            System.out.printf(Locale.US, "  %s  %5.1f%%%n",
                    swatches.get(i).hex(), swatches.get(i).proportion * 100f);
        }

        int maxContentWidth = 1472;
        int maxImageHeight = 3000;
        float aspect = original.getHeight() / (float) original.getWidth();
        int imageWidth = maxContentWidth;
        int imageHeight = Math.round(imageWidth * aspect);
        if (imageHeight > maxImageHeight) {
            imageHeight = maxImageHeight;
            imageWidth = Math.max(1, Math.round(imageHeight / aspect));
        }

        float unit = imageWidth / (float) maxContentWidth;
        int margin = Math.max(20, Math.round(64f * unit));
        int sectionGap = Math.max(12, Math.round(28f * unit));

        int count = colors.length;
        float circleGap = Math.max(8f, 20f * unit);
        float slotWidth = (imageWidth - circleGap * (count - 1)) / count;
        if (slotWidth <= 0f) {
            circleGap = 0f;
            slotWidth = imageWidth / (float) count;
        }
        float diameter = Math.min(slotWidth * 0.72f, 200f * unit);
        diameter = Math.min(diameter, slotWidth);
        float labelTextSize = Math.max(8f, Math.min(32f * unit, slotWidth * 0.20f));
        float labelGap = Math.max(8f, 18f * unit);

        Font labelFont = loadFont().deriveFont(labelTextSize);
        BufferedImage card = new BufferedImage(
                1, 1, BufferedImage.TYPE_INT_RGB);
        Graphics2D metricsGraphics = card.createGraphics();
        metricsGraphics.setFont(labelFont);
        FontMetrics metrics = metricsGraphics.getFontMetrics();
        float labelBlockHeight = metrics.getAscent() + metrics.getDescent();
        metricsGraphics.dispose();
        int paletteHeight = Math.max(
                1, Math.round(diameter + labelGap + labelBlockHeight));

        int cardWidth = imageWidth + margin * 2;
        int cardHeight = margin + imageHeight + sectionGap + paletteHeight + margin;
        card = new BufferedImage(cardWidth, cardHeight, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = card.createGraphics();
        graphics.setRenderingHint(
                RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        graphics.setRenderingHint(
                RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        graphics.setRenderingHint(
                RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        graphics.setColor(Color.WHITE);
        graphics.fillRect(0, 0, cardWidth, cardHeight);

        float imageCorner = Math.max(10f, 26f * unit);
        RoundRectangle2D.Float imageClip = new RoundRectangle2D.Float(
                margin, margin, imageWidth, imageHeight, imageCorner * 2f, imageCorner * 2f);
        graphics.setClip(imageClip);
        graphics.drawImage(original, margin, margin, imageWidth, imageHeight, null);
        graphics.setClip(null);

        float paletteTop = margin + imageHeight + sectionGap;
        graphics.setFont(labelFont);
        for (int i = 0; i < count; i++) {
            float centerX = margin + i * (slotWidth + circleGap) + slotWidth / 2f;
            float centerY = paletteTop + diameter / 2f;
            graphics.setColor(new Color(colors[i]));
            graphics.fill(new Ellipse2D.Float(
                    centerX - diameter / 2f,
                    centerY - diameter / 2f,
                    diameter,
                    diameter));
            graphics.setColor(HEX_TEXT_COLOR);
            String hex = String.format(Locale.US, "#%06X", colors[i] & 0xFFFFFF);
            float textWidth = graphics.getFontMetrics().stringWidth(hex);
            float baseline = paletteTop + diameter + labelGap + metrics.getAscent();
            graphics.drawString(hex, centerX - textWidth / 2f, baseline);
        }
        graphics.dispose();

        File output = new File(args[1]);
        if (output.getParentFile() != null) {
            output.getParentFile().mkdirs();
        }
        ImageIO.write(card, "jpg", output);
        System.out.println("Preview written: " + output.getAbsolutePath());
    }

    private static Font loadFont() {
        try {
            File fontFile = new File("/system/fonts/Roboto-Regular.ttf");
            if (fontFile.isFile()) {
                return Font.createFont(Font.TRUETYPE_FONT, fontFile);
            }
        } catch (Exception ignored) {
            // 回退到桌面默认字体。
        }
        return new Font("SansSerif", Font.PLAIN, 12);
    }
}
