import com.dsh.palettecard.PaletteExtractor;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.List;
import java.util.Locale;

/**
 * 用桌面 JDK 验证取色核心的小工具，不参与 APK 构建。
 * 用法：java PaletteCli <图片路径> [最多颜色数]
 */
public final class PaletteCli {
    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.err.println("Usage: PaletteCli <image> [maxColors]");
            System.exit(2);
        }
        int maxColors = args.length > 1 ? Integer.parseInt(args[1]) : PaletteExtractor.DEFAULT_MAX_COLORS;
        BufferedImage original = ImageIO.read(new File(args[0]));
        if (original == null) {
            System.err.println("Unsupported image: " + args[0]);
            System.exit(1);
        }

        int maxSide = 256;
        float scale = Math.min(1f, maxSide / (float) Math.max(original.getWidth(), original.getHeight()));
        int width = Math.max(1, Math.round(original.getWidth() * scale));
        int height = Math.max(1, Math.round(original.getHeight() * scale));
        BufferedImage small = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = small.createGraphics();
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        graphics.drawImage(original, 0, 0, width, height, null);
        graphics.dispose();

        int[] pixels = small.getRGB(0, 0, width, height, null, 0, width);
        List<PaletteExtractor.Swatch> swatches = PaletteExtractor.extract(pixels, width, height, maxColors);
        System.out.printf(Locale.US, "source=%dx%d analysis=%dx%d count=%d%n",
                original.getWidth(), original.getHeight(), width, height, swatches.size());
        for (PaletteExtractor.Swatch swatch : swatches) {
            System.out.printf(Locale.US, "%s  %5.1f%%%n", swatch.hex(), swatch.proportion * 100f);
        }
    }
}
