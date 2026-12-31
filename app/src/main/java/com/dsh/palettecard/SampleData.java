package com.dsh.palettecard;

/**
 * 内置示例插画的取色结果（在设备上用 ImageDecoder 解码后由 PaletteExtractor 计算）。
 * 与点击“用示例图试试”后在结果页看到的主色完全一致；
 * 调整取色算法或示例图后，需要同步更新这里的色值。
 */
public final class SampleData {
    public static final int[] PALETTE = {
            0x7A4631, // #7A4631 陶土棕
            0xAD6C53, // #AD6C53 暖陶色
            0x6C82C6, // #6C82C6 长春花蓝
            0xDFA17B, // #DFA17B 杏色
            0xB2C4D0, // #B2C4D0 海盐蓝
            0xF1C5B7  // #F1C5B7 雾粉
    };

    private SampleData() {
    }
}
