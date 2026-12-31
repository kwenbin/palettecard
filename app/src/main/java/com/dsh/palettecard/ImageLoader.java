package com.dsh.palettecard;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import android.net.Uri;
import android.util.Size;

import java.io.File;
import java.io.IOException;

/**
 * 通过系统 ImageDecoder 在本机解码图片，自动处理 EXIF 方向。
 * 只在内存里保存解码结果，不复制用户照片。
 */
public final class ImageLoader {

    public static final class LoadedImage {
        public final Bitmap bitmap;
        public final int sourceWidth;
        public final int sourceHeight;

        LoadedImage(Bitmap bitmap, int sourceWidth, int sourceHeight) {
            this.bitmap = bitmap;
            this.sourceWidth = sourceWidth;
            this.sourceHeight = sourceHeight;
        }
    }

    private ImageLoader() {
    }

    public static LoadedImage decodeUri(Context context, Uri uri, int maxSide) throws IOException {
        ImageDecoder.Source source = ImageDecoder.createSource(context.getContentResolver(), uri);
        return decode(source, maxSide);
    }

    public static LoadedImage decodeResource(Context context, int resourceId, int maxSide)
            throws IOException {
        ImageDecoder.Source source = ImageDecoder.createSource(context.getResources(), resourceId);
        return decode(source, maxSide);
    }

    public static LoadedImage decodeFile(File file, int maxSide) throws IOException {
        ImageDecoder.Source source = ImageDecoder.createSource(file);
        return decode(source, maxSide);
    }

    private static LoadedImage decode(ImageDecoder.Source source, int maxSide) throws IOException {
        final int[] sourceSize = new int[2];
        Bitmap decoded = ImageDecoder.decodeBitmap(source, (decoder, info, imageSource) -> {
            Size size = info.getSize();
            sourceSize[0] = size.getWidth();
            sourceSize[1] = size.getHeight();

            float scale = Math.min(1f,
                    maxSide / (float) Math.max(sourceSize[0], sourceSize[1]));
            if (scale < 1f) {
                decoder.setTargetSize(
                        Math.max(1, Math.round(sourceSize[0] * scale)),
                        Math.max(1, Math.round(sourceSize[1] * scale)));
            }
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            decoder.setMemorySizePolicy(ImageDecoder.MEMORY_POLICY_LOW_RAM);
        });
        return new LoadedImage(decoded, sourceSize[0], sourceSize[1]);
    }
}
