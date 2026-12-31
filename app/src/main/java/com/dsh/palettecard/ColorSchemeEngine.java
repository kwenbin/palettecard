package com.dsh.palettecard;

import java.util.Locale;

/**
 * 纯 Java 的配色方案计算。界面只负责输入基础色和滑块参数，
 * 方案颜色全部在这里按 HSL 生成，方便在桌面 JVM 上单独验证。
 */
public final class ColorSchemeEngine {

    public static final int TINTS_SHADES = 0;
    public static final int COMPLEMENTARY = 1;
    public static final int ANALOGOUS = 2;
    public static final int TRIADIC = 3;
    public static final int SPLIT_COMPLEMENTARY = 4;
    public static final int TETRADIC = 5;
    public static final int SCHEME_COUNT = 6;

    public static final int TINTS_COUNT = 9;

    /** 每个方案独立的微调参数。 */
    public static final class Params {
        public double hueOffset;   // -180..180
        public double angle;       // 方案关键角度，单位度
        public double saturation;  // 0..1，HSL S
        public double lightness;   // 0..1，HSL L（几何方案使用）
        public double darkL;       // 0..1，明度阶梯暗端
        public double lightL;      // 0..1，明度阶梯亮端

        public Params copy() {
            Params other = new Params();
            other.hueOffset = hueOffset;
            other.angle = angle;
            other.saturation = saturation;
            other.lightness = lightness;
            other.darkL = darkL;
            other.lightL = lightL;
            return other;
        }
    }

    private ColorSchemeEngine() {
    }

    public static void resetParams(int scheme, int baseColor, Params params) {
        double[] hsl = rgbToHsl(baseColor);
        params.hueOffset = 0;
        params.saturation = hsl[1];
        params.lightness = hsl[2];
        params.darkL = 0.20;
        params.lightL = 0.90;
        switch (scheme) {
            case COMPLEMENTARY:
                params.angle = 180;
                break;
            case ANALOGOUS:
                params.angle = 30;
                break;
            case TRIADIC:
                params.angle = 120;
                break;
            case SPLIT_COMPLEMENTARY:
                params.angle = 30;
                break;
            case TETRADIC:
                params.angle = 90;
                break;
            case TINTS_SHADES:
            default:
                params.angle = 0;
                break;
        }
    }

    public static int[] generate(int scheme, int baseColor, Params params) {
        double[] baseHsl = rgbToHsl(baseColor);
        double hue = normalizeHue(baseHsl[0] + params.hueOffset);
        double saturation = clamp01(params.saturation);
        if (scheme == TINTS_SHADES) {
            double dark = clamp01(Math.min(params.darkL, params.lightL));
            double light = clamp01(Math.max(params.darkL, params.lightL));
            int[] colors = new int[TINTS_COUNT];
            for (int i = 0; i < TINTS_COUNT; i++) {
                double position = i / (double) (TINTS_COUNT - 1);
                colors[i] = hslToRgb(hue, saturation, dark + (light - dark) * position);
            }
            return colors;
        }

        double lightness = clamp01(params.lightness);
        double angle = params.angle;
        double[] offsets;
        switch (scheme) {
            case COMPLEMENTARY:
                offsets = new double[]{0, angle};
                break;
            case ANALOGOUS:
                offsets = new double[]{0, angle, -angle};
                break;
            case TRIADIC:
                offsets = new double[]{0, angle, -angle};
                break;
            case SPLIT_COMPLEMENTARY:
                offsets = new double[]{0, 180 - angle, 180 + angle};
                break;
            case TETRADIC:
                offsets = new double[]{0, angle, 2 * angle, 3 * angle};
                break;
            default:
                offsets = new double[]{0};
                break;
        }
        int[] colors = new int[offsets.length];
        for (int i = 0; i < offsets.length; i++) {
            colors[i] = hslToRgb(
                    normalizeHue(hue + offsets[i]), saturation, lightness);
        }
        return colors;
    }

    /** HSL（H:0..360, S/L:0..1） */
    public static double[] rgbToHsl(int rgb) {
        double r = ((rgb >> 16) & 0xFF) / 255.0;
        double g = ((rgb >> 8) & 0xFF) / 255.0;
        double b = (rgb & 0xFF) / 255.0;
        double max = Math.max(r, Math.max(g, b));
        double min = Math.min(r, Math.min(g, b));
        double lightness = (max + min) / 2.0;
        double delta = max - min;
        double hue = 0;
        double saturation = 0;
        if (delta > 1e-12) {
            saturation = delta / (1.0 - Math.abs(2.0 * lightness - 1.0));
            if (max == r) {
                hue = 60.0 * (((g - b) / delta) % 6.0);
            } else if (max == g) {
                hue = 60.0 * (((b - r) / delta) + 2.0);
            } else {
                hue = 60.0 * (((r - g) / delta) + 4.0);
            }
            hue = normalizeHue(hue);
        }
        return new double[]{hue, clamp01(saturation), clamp01(lightness)};
    }

    public static int hslToRgb(double hue, double saturation, double lightness) {
        double h = normalizeHue(hue) / 360.0;
        double s = clamp01(saturation);
        double l = clamp01(lightness);
        if (s <= 1e-12) {
            int gray = toByte(l * 255.0);
            return (gray << 16) | (gray << 8) | gray;
        }
        double q = l < 0.5 ? l * (1.0 + s) : l + s - l * s;
        double p = 2.0 * l - q;
        double r = hueToChannel(p, q, h + 1.0 / 3.0);
        double g = hueToChannel(p, q, h);
        double b = hueToChannel(p, q, h - 1.0 / 3.0);
        return (toByte(r * 255.0) << 16)
                | (toByte(g * 255.0) << 8)
                | toByte(b * 255.0);
    }

    private static double hueToChannel(double p, double q, double t) {
        double value = t;
        if (value < 0) {
            value += 1;
        } else if (value > 1) {
            value -= 1;
        }
        if (value < 1.0 / 6.0) {
            return p + (q - p) * 6.0 * value;
        }
        if (value < 0.5) {
            return q;
        }
        if (value < 2.0 / 3.0) {
            return p + (q - p) * (2.0 / 3.0 - value) * 6.0;
        }
        return p;
    }

    /** HSV（H:0..360, S/V:0..1） */
    public static double[] rgbToHsv(int rgb) {
        double r = ((rgb >> 16) & 0xFF) / 255.0;
        double g = ((rgb >> 8) & 0xFF) / 255.0;
        double b = (rgb & 0xFF) / 255.0;
        double max = Math.max(r, Math.max(g, b));
        double min = Math.min(r, Math.min(g, b));
        double delta = max - min;
        double hue = 0;
        if (delta > 1e-12) {
            if (max == r) {
                hue = 60.0 * (((g - b) / delta) % 6.0);
            } else if (max == g) {
                hue = 60.0 * (((b - r) / delta) + 2.0);
            } else {
                hue = 60.0 * (((r - g) / delta) + 4.0);
            }
            hue = normalizeHue(hue);
        }
        double saturation = max <= 1e-12 ? 0 : delta / max;
        return new double[]{hue, clamp01(saturation), clamp01(max)};
    }

    public static int hsvToRgb(double hue, double saturation, double value) {
        double h = normalizeHue(hue);
        double s = clamp01(saturation);
        double v = clamp01(value);
        double c = v * s;
        double hPrime = h / 60.0;
        double x = c * (1.0 - Math.abs((hPrime % 2.0) - 1.0));
        double r = 0;
        double g = 0;
        double b = 0;
        if (hPrime < 1) {
            r = c;
            g = x;
        } else if (hPrime < 2) {
            r = x;
            g = c;
        } else if (hPrime < 3) {
            g = c;
            b = x;
        } else if (hPrime < 4) {
            g = x;
            b = c;
        } else if (hPrime < 5) {
            r = x;
            b = c;
        } else {
            r = c;
            b = x;
        }
        double m = v - c;
        return (toByte((r + m) * 255.0) << 16)
                | (toByte((g + m) * 255.0) << 8)
                | toByte((b + m) * 255.0);
    }

    /** 支持 #RRGGBB、RRGGBB、#RGB、RGB；不合法时返回 -1。 */
    public static int parseHexColor(String text) {
        if (text == null) {
            return -1;
        }
        String value = text.trim();
        if (value.startsWith("#")) {
            value = value.substring(1);
        }
        if (value.length() == 3) {
            StringBuilder expanded = new StringBuilder(6);
            for (int i = 0; i < 3; i++) {
                char c = value.charAt(i);
                expanded.append(c).append(c);
            }
            value = expanded.toString();
        } else if (value.length() != 6) {
            return -1;
        }
        for (int i = 0; i < 6; i++) {
            char c = value.charAt(i);
            boolean hexagonal = (c >= '0' && c <= '9')
                    || (c >= 'a' && c <= 'f')
                    || (c >= 'A' && c <= 'F');
            if (!hexagonal) {
                return -1;
            }
        }
        return Integer.parseInt(value, 16);
    }

    public static String formatHex(int rgb) {
        return String.format(Locale.US, "#%06X", rgb & 0xFFFFFF);
    }

    /** 纯黑 / 纯白在 HSL 的明度端点上，色相旋转不会产生新颜色。 */
    public static boolean isPureBlackOrWhite(int rgb) {
        int color = rgb & 0xFFFFFF;
        return color == 0x000000 || color == 0xFFFFFF;
    }

    /** 接近纯黑、纯白或灰色时，几何色相旋转会退化。 */
    public static boolean isAchromatic(int rgb) {
        double[] hsl = rgbToHsl(rgb);
        return hsl[1] < 0.02 || hsl[2] < 0.02 || hsl[2] > 0.98;
    }

    private static double clamp01(double value) {
        return Math.max(0.0, Math.min(1.0, value));
    }

    private static double normalizeHue(double hue) {
        double value = hue % 360.0;
        return value < 0 ? value + 360.0 : value;
    }

    private static int toByte(double value) {
        int rounded = (int) Math.round(value);
        return Math.max(0, Math.min(255, rounded));
    }
}
