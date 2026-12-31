package com.dsh.palettecard;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * 纯 Java 的主色提取器，不依赖 Android。
 *
 * 思路：
 * 1. 把像素量化到 15 bit RGB 直方图，减少噪声和计算量；
 * 2. 在感知均匀的 OKLab 空间里做加权 K-Means；
 * 3. 合并非常接近的聚类，再加入少量“点缀色”，避免整张色卡只剩褐色和蓝色；
 * 4. 按明度从暗到亮排列，得到最多 maxColors 个颜色。
 */
public final class PaletteExtractor {

    public static final int DEFAULT_MAX_COLORS = 6;

    private static final int KMEANS_CLUSTERS = 16;
    private static final int MAX_ITERATIONS = 24;
    private static final int MAX_SAMPLES = 120_000;

    private static final float MERGE_DISTANCE = 0.075f;
    private static final float DOMINANT_MIN_DISTANCE = 0.09f;
    private static final float ACCENT_MIN_DISTANCE = 0.10f;
    private static final float ACCENT_MIN_CHROMA = 0.04f;
    private static final float ACCENT_MIN_PROPORTION = 0.005f;
    private static final float ACCENT_DISTANCE_FACTOR = 0.20f;

    private static final long RANDOM_SEED = 0x5EEDL;

    private static final float[] SRGB_TO_LINEAR = new float[256];

    static {
        for (int i = 0; i < 256; i++) {
            float c = i / 255f;
            SRGB_TO_LINEAR[i] = c <= 0.04045f
                    ? c / 12.92f
                    : (float) Math.pow((c + 0.055f) / 1.055f, 2.4f);
        }
    }

    private PaletteExtractor() {
    }

    public static final class Swatch {
        /** 0xRRGGBB */
        public final int color;
        /** 占不透明采样像素的比例，0..1 */
        public final float proportion;

        Swatch(int color, float proportion) {
            this.color = color & 0xFFFFFF;
            this.proportion = proportion;
        }

        public String hex() {
            return String.format(Locale.US, "#%06X", color);
        }
    }

    private static final class Cluster {
        float weight;
        float labL;
        float labA;
        float labB;
        float red;
        float green;
        float blue;

        float distanceTo(Cluster other) {
            float dl = labL - other.labL;
            float da = labA - other.labA;
            float db = labB - other.labB;
            return (float) Math.sqrt(dl * dl + da * da + db * db);
        }
    }

    public static List<Swatch> extract(int[] pixels, int width, int height) {
        return extract(pixels, width, height, DEFAULT_MAX_COLORS);
    }

    public static List<Swatch> extract(int[] pixels, int width, int height, int maxColors) {
        if (pixels == null || width <= 0 || height <= 0) {
            return new ArrayList<>();
        }
        if (pixels.length < width * height) {
            throw new IllegalArgumentException("pixels is smaller than width * height");
        }
        int wanted = Math.max(1, Math.min(maxColors, 24));

        int step = 1;
        long totalPixels = (long) width * height;
        if (totalPixels > MAX_SAMPLES) {
            step = (int) Math.ceil(Math.sqrt(totalPixels / (double) MAX_SAMPLES));
            if (step < 1) {
                step = 1;
            }
        }

        int[] counts = new int[1 << 15];
        int[] sumR = new int[1 << 15];
        int[] sumG = new int[1 << 15];
        int[] sumB = new int[1 << 15];

        int sampled = 0;
        int offset = step / 2;
        for (int y = offset; y < height; y += step) {
            int row = y * width;
            for (int x = offset; x < width; x += step) {
                int pixel = pixels[row + x];
                if ((pixel >>> 24) < 128) {
                    continue;
                }
                int r = (pixel >> 16) & 0xFF;
                int g = (pixel >> 8) & 0xFF;
                int b = pixel & 0xFF;
                int index = ((r >> 3) << 10) | ((g >> 3) << 5) | (b >> 3);
                counts[index]++;
                sumR[index] += r;
                sumG[index] += g;
                sumB[index] += b;
                sampled++;
            }
        }
        if (sampled == 0) {
            return new ArrayList<>();
        }

        int occupied = 0;
        for (int count : counts) {
            if (count > 0) {
                occupied++;
            }
        }
        if (occupied == 0) {
            return new ArrayList<>();
        }

        float[] binWeight = new float[occupied];
        float[] binL = new float[occupied];
        float[] binA = new float[occupied];
        float[] binB = new float[occupied];
        float[] binR = new float[occupied];
        float[] binG = new float[occupied];
        float[] binBlue = new float[occupied];

        float[] lab = new float[3];
        int cursor = 0;
        for (int index = 0; index < counts.length; index++) {
            int count = counts[index];
            if (count == 0) {
                continue;
            }
            float r = sumR[index] / (float) count;
            float g = sumG[index] / (float) count;
            float b = sumB[index] / (float) count;
            binWeight[cursor] = count;
            binR[cursor] = r;
            binG[cursor] = g;
            binBlue[cursor] = b;
            rgbToOklab(r, g, b, lab);
            binL[cursor] = lab[0];
            binA[cursor] = lab[1];
            binB[cursor] = lab[2];
            cursor++;
        }

        int clusterCount = Math.min(KMEANS_CLUSTERS, occupied);
        float[] centerL = new float[clusterCount];
        float[] centerA = new float[clusterCount];
        float[] centerB = new float[clusterCount];

        Random random = new Random(RANDOM_SEED);
        int usedCenters = chooseInitialCenters(
                binWeight, binL, binA, binB, centerL, centerA, centerB, random);

        int[] assignment = new int[occupied];
        for (int i = 0; i < occupied; i++) {
            assignment[i] = -1;
        }
        for (int iteration = 0; iteration < MAX_ITERATIONS; iteration++) {
            double[] weightSum = new double[usedCenters];
            double[] lSum = new double[usedCenters];
            double[] aSum = new double[usedCenters];
            double[] bSum = new double[usedCenters];
            boolean changed = false;

            for (int i = 0; i < occupied; i++) {
                int best = 0;
                float bestDistance = Float.MAX_VALUE;
                for (int j = 0; j < usedCenters; j++) {
                    float dl = binL[i] - centerL[j];
                    float da = binA[i] - centerA[j];
                    float db = binB[i] - centerB[j];
                    float distance = dl * dl + da * da + db * db;
                    if (distance < bestDistance) {
                        bestDistance = distance;
                        best = j;
                    }
                }
                if (assignment[i] != best) {
                    assignment[i] = best;
                    changed = true;
                }
                double weight = binWeight[i];
                weightSum[best] += weight;
                lSum[best] += (double) binL[i] * weight;
                aSum[best] += (double) binA[i] * weight;
                bSum[best] += (double) binB[i] * weight;
            }

            for (int j = 0; j < usedCenters; j++) {
                if (weightSum[j] > 0) {
                    centerL[j] = (float) (lSum[j] / weightSum[j]);
                    centerA[j] = (float) (aSum[j] / weightSum[j]);
                    centerB[j] = (float) (bSum[j] / weightSum[j]);
                }
            }
            if (!changed) {
                break;
            }
        }

        double[] clusterWeight = new double[usedCenters];
        double[] clusterL = new double[usedCenters];
        double[] clusterA = new double[usedCenters];
        double[] clusterB = new double[usedCenters];
        double[] clusterR = new double[usedCenters];
        double[] clusterG = new double[usedCenters];
        double[] clusterBlue = new double[usedCenters];
        for (int i = 0; i < occupied; i++) {
            int j = assignment[i];
            if (j < 0) {
                continue;
            }
            double weight = binWeight[i];
            clusterWeight[j] += weight;
            clusterL[j] += (double) centerL[j] * weight;
            clusterA[j] += (double) centerA[j] * weight;
            clusterB[j] += (double) centerB[j] * weight;
            clusterR[j] += (double) binR[i] * weight;
            clusterG[j] += (double) binG[i] * weight;
            clusterBlue[j] += (double) binBlue[i] * weight;
        }

        List<Cluster> clusters = new ArrayList<>();
        for (int j = 0; j < usedCenters; j++) {
            if (clusterWeight[j] <= 0) {
                continue;
            }
            Cluster cluster = new Cluster();
            cluster.weight = (float) clusterWeight[j];
            cluster.labL = (float) (clusterL[j] / clusterWeight[j]);
            cluster.labA = (float) (clusterA[j] / clusterWeight[j]);
            cluster.labB = (float) (clusterB[j] / clusterWeight[j]);
            cluster.red = (float) (clusterR[j] / clusterWeight[j]);
            cluster.green = (float) (clusterG[j] / clusterWeight[j]);
            cluster.blue = (float) (clusterBlue[j] / clusterWeight[j]);
            clusters.add(cluster);
        }
        if (clusters.isEmpty()) {
            return new ArrayList<>();
        }
        clusters.sort((left, right) -> Float.compare(right.weight, left.weight));

        List<Cluster> groups = new ArrayList<>();
        for (Cluster cluster : clusters) {
            Cluster nearest = null;
            float nearestDistance = Float.MAX_VALUE;
            for (Cluster group : groups) {
                float distance = group.distanceTo(cluster);
                if (distance < nearestDistance) {
                    nearestDistance = distance;
                    nearest = group;
                }
            }
            if (nearest != null && nearestDistance < MERGE_DISTANCE) {
                float total = nearest.weight + cluster.weight;
                nearest.labL = (nearest.labL * nearest.weight + cluster.labL * cluster.weight) / total;
                nearest.labA = (nearest.labA * nearest.weight + cluster.labA * cluster.weight) / total;
                nearest.labB = (nearest.labB * nearest.weight + cluster.labB * cluster.weight) / total;
                nearest.red = (nearest.red * nearest.weight + cluster.red * cluster.weight) / total;
                nearest.green = (nearest.green * nearest.weight + cluster.green * cluster.weight) / total;
                nearest.blue = (nearest.blue * nearest.weight + cluster.blue * cluster.weight) / total;
                nearest.weight = total;
            } else {
                groups.add(cluster);
            }
        }
        groups.sort((left, right) -> Float.compare(right.weight, left.weight));

        List<Cluster> selected = select(groups, wanted);

        selected.sort((left, right) -> {
            int byLightness = Float.compare(left.labL, right.labL);
            if (byLightness != 0) {
                return byLightness;
            }
            return Float.compare(right.weight, left.weight);
        });

        float totalWeight = 0f;
        for (Cluster group : groups) {
            totalWeight += group.weight;
        }
        List<Swatch> result = new ArrayList<>(selected.size());
        for (Cluster cluster : selected) {
            int color = (clampByte(cluster.red) << 16)
                    | (clampByte(cluster.green) << 8)
                    | clampByte(cluster.blue);
            result.add(new Swatch(color, cluster.weight / totalWeight));
        }
        return result;
    }

    private static int chooseInitialCenters(
            float[] weights,
            float[] l,
            float[] a,
            float[] b,
            float[] centerL,
            float[] centerA,
            float[] centerB,
            Random random) {
        int n = weights.length;
        int clusterCount = centerL.length;
        double totalWeight = 0;
        for (float weight : weights) {
            totalWeight += weight;
        }
        int first = pickWeighted(weights, null, totalWeight, random);
        centerL[0] = l[first];
        centerA[0] = a[first];
        centerB[0] = b[first];

        float[] minDistanceSq = new float[n];
        for (int i = 0; i < n; i++) {
            float dl = l[i] - centerL[0];
            float da = a[i] - centerA[0];
            float db = b[i] - centerB[0];
            minDistanceSq[i] = dl * dl + da * da + db * db;
        }

        int used = 1;
        while (used < clusterCount) {
            double totalScore = 0;
            for (int i = 0; i < n; i++) {
                totalScore += weights[i] * (double) minDistanceSq[i];
            }
            if (totalScore <= 1e-12) {
                break;
            }
            int next = pickWeighted(weights, minDistanceSq, totalScore, random);
            centerL[used] = l[next];
            centerA[used] = a[next];
            centerB[used] = b[next];
            for (int i = 0; i < n; i++) {
                float dl = l[i] - centerL[used];
                float da = a[i] - centerA[used];
                float db = b[i] - centerB[used];
                float distance = dl * dl + da * da + db * db;
                if (distance < minDistanceSq[i]) {
                    minDistanceSq[i] = distance;
                }
            }
            used++;
        }
        return used;
    }

    private static int pickWeighted(
            float[] weights, float[] scoreFactors, double total, Random random) {
        double target = random.nextDouble() * total;
        double accumulated = 0;
        int last = 0;
        for (int i = 0; i < weights.length; i++) {
            double score = weights[i] * (scoreFactors == null ? 1d : scoreFactors[i]);
            if (score <= 0) {
                continue;
            }
            accumulated += score;
            last = i;
            if (accumulated >= target) {
                return i;
            }
        }
        return last;
    }

    private static List<Cluster> select(List<Cluster> groups, int maxColors) {
        float totalWeight = 0;
        for (Cluster group : groups) {
            totalWeight += group.weight;
        }
        int accentCount = maxColors >= 5 ? 2 : (maxColors >= 3 ? 1 : 0);
        int dominantTarget = maxColors - accentCount;

        boolean[] used = new boolean[groups.size()];
        List<Cluster> selected = new ArrayList<>(maxColors);

        for (int i = 0; i < groups.size() && selected.size() < dominantTarget; i++) {
            Cluster candidate = groups.get(i);
            boolean farEnough = true;
            for (Cluster chosen : selected) {
                if (chosen.distanceTo(candidate) < DOMINANT_MIN_DISTANCE) {
                    farEnough = false;
                    break;
                }
            }
            if (farEnough) {
                selected.add(candidate);
                used[i] = true;
            }
        }

        for (int accent = 0; accent < accentCount; accent++) {
            int bestIndex = -1;
            double bestScore = -1;
            for (int i = 0; i < groups.size(); i++) {
                if (used[i]) {
                    continue;
                }
                Cluster candidate = groups.get(i);
                float proportion = candidate.weight / totalWeight;
                if (proportion < ACCENT_MIN_PROPORTION) {
                    continue;
                }
                float chroma = (float) Math.sqrt(
                        candidate.labA * candidate.labA + candidate.labB * candidate.labB);
                if (chroma < ACCENT_MIN_CHROMA) {
                    continue;
                }
                float minDistance = Float.MAX_VALUE;
                for (Cluster chosen : selected) {
                    minDistance = Math.min(minDistance, chosen.distanceTo(candidate));
                }
                if (!selected.isEmpty() && minDistance < ACCENT_MIN_DISTANCE) {
                    continue;
                }
                if (selected.isEmpty()) {
                    minDistance = ACCENT_DISTANCE_FACTOR;
                }
                double score = chroma
                        * Math.sqrt(proportion)
                        * Math.min(1.0, minDistance / ACCENT_DISTANCE_FACTOR);
                if (score > bestScore) {
                    bestScore = score;
                    bestIndex = i;
                }
            }
            if (bestIndex >= 0) {
                selected.add(groups.get(bestIndex));
                used[bestIndex] = true;
            }
        }

        for (int i = 0; i < groups.size() && selected.size() < maxColors; i++) {
            if (!used[i]) {
                selected.add(groups.get(i));
                used[i] = true;
            }
        }
        return selected;
    }

    private static void rgbToOklab(float r, float g, float b, float[] out) {
        float lr = SRGB_TO_LINEAR[Math.round(r)];
        float lg = SRGB_TO_LINEAR[Math.round(g)];
        float lb = SRGB_TO_LINEAR[Math.round(b)];

        double l = 0.4122214708 * lr + 0.5363325363 * lg + 0.0514459929 * lb;
        double m = 0.2119034982 * lr + 0.6806995451 * lg + 0.1073969566 * lb;
        double s = 0.0883024619 * lr + 0.2817188376 * lg + 0.6299787005 * lb;
        l = Math.cbrt(l);
        m = Math.cbrt(m);
        s = Math.cbrt(s);

        out[0] = (float) (0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s);
        out[1] = (float) (1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s);
        out[2] = (float) (0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s);
    }

    private static int clampByte(float value) {
        int rounded = Math.round(value);
        if (rounded < 0) {
            return 0;
        }
        if (rounded > 255) {
            return 255;
        }
        return rounded;
    }
}
