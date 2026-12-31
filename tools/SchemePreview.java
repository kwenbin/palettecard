import com.dsh.palettecard.ColorSchemeEngine;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;

/**
 * 桌面验证六种配色方案，并生成与 App 导出风格一致的配色方案卡片预览。
 * 用法：java SchemePreview [基础色 #RRGGBB] [方案 0-5] [输出 JPG]
 */
public final class SchemePreview {

    private static final Color HEX_TEXT_COLOR = new Color(0x8C, 0x80, 0x76);

    private SchemePreview() {
    }

    public static void main(String[] args) throws Exception {
        String baseText = args.length > 0 ? args[0] : "#D57FA7";
        int base = ColorSchemeEngine.parseHexColor(baseText);
        if (base < 0) {
            System.err.println("Invalid color: " + baseText);
            System.exit(2);
        }
        int scheme = args.length > 1 ? Integer.parseInt(args[1]) : 0;
        String outputPath = args.length > 2 ? args[2] : "docs/scheme-preview.jpg";

        System.out.println("Base: " + ColorSchemeEngine.formatHex(base));
        int[] selectedColors = null;
        for (int i = 0; i < ColorSchemeEngine.SCHEME_COUNT; i++) {
            ColorSchemeEngine.Params params = new ColorSchemeEngine.Params();
            ColorSchemeEngine.resetParams(i, base, params);
            int[] colors = ColorSchemeEngine.generate(i, base, params);
            StringBuilder builder = new StringBuilder();
            builder.append(i).append(": ");
            for (int color : colors) {
                builder.append(ColorSchemeEngine.formatHex(color)).append(' ');
            }
            System.out.println(builder);
            if (i == scheme) {
                selectedColors = colors;
            }
        }
        if (selectedColors == null) {
            System.err.println("Scheme must be 0..5");
            System.exit(2);
        }

        int contentWidth = 1472;
        int margin = 64;
        int sectionGap = 28;
        int inputHeight = Math.round(contentWidth * 0.34f);
        int count = selectedColors.length;
        float circleGap = Math.max(8f, 20f);
        float slotWidth = (contentWidth - circleGap * (count - 1)) / count;
        float diameter = Math.min(slotWidth * 0.72f, 200f);
        diameter = Math.min(diameter, slotWidth);
        float labelTextSize = Math.max(8f, Math.min(32f, slotWidth * 0.20f));
        float labelGap = Math.max(8f, 18f);
        Font labelFont = loadFont().deriveFont(labelTextSize);

        BufferedImage scratch = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB);
        Graphics2D scratchGraphics = scratch.createGraphics();
        scratchGraphics.setFont(labelFont);
        FontMetrics labelMetrics = scratchGraphics.getFontMetrics();
        int paletteHeight = Math.round(
                diameter + labelGap + labelMetrics.getAscent() + labelMetrics.getDescent());
        scratchGraphics.dispose();

        int cardWidth = contentWidth + margin * 2;
        int cardHeight = margin + inputHeight + sectionGap + paletteHeight + margin;
        BufferedImage card = new BufferedImage(cardWidth, cardHeight, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = card.createGraphics();
        graphics.setRenderingHint(
                RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        graphics.setRenderingHint(
                RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        graphics.setRenderingHint(
                RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        graphics.setColor(Color.WHITE);
        graphics.fillRect(0, 0, cardWidth, cardHeight);

        graphics.setColor(new Color(base));
        graphics.fillRoundRect(
                margin, margin, contentWidth, inputHeight, 52, 52);
        graphics.setColor(new Color(0x22000000, true));
        graphics.drawRoundRect(
                margin, margin, contentWidth, inputHeight, 52, 52);

        float inputFontSize = Math.min(inputHeight * 0.16f, contentWidth * 0.065f);
        Font inputFont = loadFont().deriveFont(inputFontSize);
        graphics.setFont(inputFont);
        graphics.setColor(labelColor(base));
        String inputHex = ColorSchemeEngine.formatHex(base);
        FontMetrics inputMetrics = graphics.getFontMetrics();
        graphics.drawString(
                inputHex,
                (cardWidth - inputMetrics.stringWidth(inputHex)) / 2f,
                margin + inputHeight / 2f
                        + (inputMetrics.getAscent() - inputMetrics.getDescent()) / 2f);

        graphics.setFont(labelFont);
        float paletteTop = margin + inputHeight + sectionGap;
        for (int i = 0; i < count; i++) {
            float centerX = margin + i * (slotWidth + circleGap) + slotWidth / 2f;
            float centerY = paletteTop + diameter / 2f;
            graphics.setColor(new Color(selectedColors[i]));
            graphics.fillOval(
                    Math.round(centerX - diameter / 2f),
                    Math.round(centerY - diameter / 2f),
                    Math.round(diameter),
                    Math.round(diameter));
            graphics.setColor(new Color(0x22000000, true));
            graphics.drawOval(
                    Math.round(centerX - diameter / 2f),
                    Math.round(centerY - diameter / 2f),
                    Math.round(diameter),
                    Math.round(diameter));
            String hex = ColorSchemeEngine.formatHex(selectedColors[i]);
            graphics.setColor(HEX_TEXT_COLOR);
            float textWidth = graphics.getFontMetrics().stringWidth(hex);
            float baseline = paletteTop + diameter + labelGap
                    + graphics.getFontMetrics().getAscent();
            graphics.drawString(hex, centerX - textWidth / 2f, baseline);
        }
        graphics.dispose();

        File output = new File(outputPath);
        if (output.getParentFile() != null) {
            output.getParentFile().mkdirs();
        }
        ImageIO.write(card, "jpg", output);
        System.out.println("Preview written: " + output.getAbsolutePath());
    }

    private static Color labelColor(int rgb) {
        double luminance = relativeLuminance(rgb);
        double darkLuminance = relativeLuminance(0x201B17);
        double withDark = (luminance + 0.05) / (darkLuminance + 0.05);
        double withLight = 1.05 / (luminance + 0.05);
        return withDark >= withLight ? new Color(0x201B17) : Color.WHITE;
    }

    private static double relativeLuminance(int rgb) {
        double red = linearize((rgb >> 16) & 0xFF);
        double green = linearize((rgb >> 8) & 0xFF);
        double blue = linearize(rgb & 0xFF);
        return 0.2126 * red + 0.7152 * green + 0.0722 * blue;
    }

    private static double linearize(int channel) {
        double value = channel / 255.0;
        return value <= 0.04045 ? value / 12.92 : Math.pow((value + 0.055) / 1.055, 2.4);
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
