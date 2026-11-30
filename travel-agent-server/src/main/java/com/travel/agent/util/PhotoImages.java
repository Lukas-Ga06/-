package com.travel.agent.util;

import net.coobird.thumbnailator.Thumbnails;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Iterator;

/**
 * 照片压缩与缩略图（足迹照片用）。
 *
 * <p>EXIF 方向由本类自己解释：Thumbnailator 解码时只读像素、不读 Orientation，
 * 手机竖拍的图不先旋转就会横躺。这里先按 Orientation 把像素转到「显示方向」再缩放，
 * 原图重编码后不再写回方向信息（像素已经是正的）。
 *
 * <p>原图只在「JPEG 且长边超过 {@link #MAX_ORIGINAL_EDGE}」时按比例收到 2400 并重编码：
 * 重编码是有损的，小图以及 PNG / GIF / WebP 一律保存原始字节——否则动图会只剩一帧、透明底会变黑。
 * 不可解码的输入（HEIC、损坏文件、测试里的占位图）返回原始字节且不产缩略图，
 * 上传不因为「服务端解不了这张图」而失败，浏览时回退原图。
 *
 * <p>解压前先只读文件头取宽高：10MB 的 JPEG 可以是几万像素见方，
 * 直接解码等于给上传接口留一条内存打爆路径，超过 {@link #MAX_PIXELS} 的按不可解码处理。
 */
public final class PhotoImages {

    /** 原图长边上限：超过才重编码 */
    public static final int MAX_ORIGINAL_EDGE = 2400;
    /** 缩略图长边 */
    public static final int THUMBNAIL_EDGE = 480;
    /** 重编码 / 缩略图的 JPEG 质量 */
    public static final double ORIGINAL_QUALITY = 0.85;
    public static final double THUMBNAIL_QUALITY = 0.8;
    public static final String THUMBNAIL_CONTENT_TYPE = "image/jpeg";

    /** 解码像素数上限（40MP）：超过视为不可解码，避免解压炸弹打爆堆 */
    private static final long MAX_PIXELS = 40_000_000L;
    private static final String THUMBNAIL_PREFIX = "thumb_";

    private PhotoImages() {
    }

    /** 处理结果：要落盘的原图字节 + 缩略图字节（不可解码时为 null） */
    public record Processed(byte[] originalBytes, byte[] thumbnailBytes) {
    }

    /**
     * 上传链路的入口：按需重编码原图并生成缩略图；任一步失败都退回原始字节，不阻断上传。
     */
    public static Processed process(byte[] source, String detectedType) {
        BufferedImage image = decode(source);
        if (image == null) {
            return new Processed(source, null);
        }
        BufferedImage normalized = orient(image, exifOrientation(source));
        byte[] stored = source;
        if (ImageSignatures.JPEG.equals(detectedType)
                && Math.max(normalized.getWidth(), normalized.getHeight()) > MAX_ORIGINAL_EDGE) {
            stored = encodeJpeg(normalized, scaleFor(normalized, MAX_ORIGINAL_EDGE), ORIGINAL_QUALITY);
        }
        return new Processed(stored, encodeJpeg(normalized, scaleFor(normalized, THUMBNAIL_EDGE), THUMBNAIL_QUALITY));
    }

    /** 只生成缩略图（存量照片首次读取时懒生成）；不可解码返回 null */
    public static byte[] thumbnail(byte[] source) {
        BufferedImage image = decode(source);
        if (image == null) {
            return null;
        }
        BufferedImage normalized = orient(image, exifOrientation(source));
        return encodeJpeg(normalized, scaleFor(normalized, THUMBNAIL_EDGE), THUMBNAIL_QUALITY);
    }

    /** 缩略图对象名：原图名加 thumb_ 前缀、统一 .jpg（不加列也能按规则定位，删除时两份都清） */
    public static String thumbnailName(String storedName) {
        int dot = storedName.lastIndexOf('.');
        String base = dot < 0 ? storedName : storedName.substring(0, dot);
        return THUMBNAIL_PREFIX + base + ".jpg";
    }

    /** 按长边读取尺寸后整图解码；读不了 / 太大返回 null（调用方按原始字节保存） */
    private static BufferedImage decode(byte[] source) {
        try (ImageInputStream input = ImageIO.createImageInputStream(new ByteArrayInputStream(source))) {
            if (input == null) {
                return null;
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                return null;
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(input, true, true);
                long pixels = (long) reader.getWidth(0) * reader.getHeight(0);
                if (pixels <= 0 || pixels > MAX_PIXELS) {
                    return null;
                }
                return reader.read(0);
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /**
     * 按 EXIF Orientation 把像素转到显示方向；1（正常）直接返回原图。
     * 目标尺寸在 5-8 时交换宽高，仿射矩阵见 {@link #transformOf}。
     */
    private static BufferedImage orient(BufferedImage source, int orientation) {
        if (orientation <= 1 || orientation > 8) {
            return source;
        }
        int width = source.getWidth();
        int height = source.getHeight();
        boolean swapped = orientation >= 5;
        BufferedImage target = new BufferedImage(swapped ? height : width, swapped ? width : height,
                BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = target.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.drawImage(source, transformOf(orientation, width, height), null);
        } finally {
            graphics.dispose();
        }
        return target;
    }

    /** 源坐标到目标坐标的仿射矩阵：x' = m00·x + m01·y + m02，y' = m10·x + m11·y + m12 */
    private static AffineTransform transformOf(int orientation, int width, int height) {
        return switch (orientation) {
            case 2 -> new AffineTransform(-1, 0, 0, 1, width, 0);
            case 3 -> new AffineTransform(-1, 0, 0, -1, width, height);
            case 4 -> new AffineTransform(1, 0, 0, -1, 0, height);
            case 5 -> new AffineTransform(0, 1, 1, 0, 0, 0);
            case 6 -> new AffineTransform(0, 1, -1, 0, height, 0);
            case 7 -> new AffineTransform(0, -1, -1, 0, height, width);
            case 8 -> new AffineTransform(0, -1, 1, 0, 0, width);
            default -> new AffineTransform();
        };
    }

    /** 缩略图缩放比：不放大（小图保持原尺寸），只把长边收到上限 */
    private static double scaleFor(BufferedImage image, int edge) {
        int longest = Math.max(image.getWidth(), image.getHeight());
        return longest <= edge ? 1.0 : (double) edge / longest;
    }

    /** 先铺白底再绘制：透明 PNG 转 JPEG 时不会变成黑底 */
    private static BufferedImage toRgb(BufferedImage image) {
        if (image.getType() == BufferedImage.TYPE_INT_RGB) {
            return image;
        }
        BufferedImage rgb = new BufferedImage(image.getWidth(), image.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = rgb.createGraphics();
        try {
            graphics.setColor(Color.WHITE);
            graphics.fillRect(0, 0, image.getWidth(), image.getHeight());
            graphics.drawImage(image, 0, 0, null);
        } finally {
            graphics.dispose();
        }
        return rgb;
    }

    private static byte[] encodeJpeg(BufferedImage image, double scale, double quality) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            Thumbnails.of(toRgb(image)).scale(scale).outputFormat("jpg").outputQuality(quality)
                    .toOutputStream(out);
        } catch (IOException e) {
            throw new IllegalStateException("照片编码失败", e);
        }
        return out.toByteArray();
    }

    /** 读取 JPEG 的 EXIF Orientation（1-8）；非 JPEG、无 EXIF 或结构异常一律按 1（不旋转） */
    static int exifOrientation(byte[] data) {
        if (!ImageSignatures.JPEG.equals(ImageSignatures.detect(data))) {
            return 1;
        }
        int pos = 2;
        while (pos + 4 <= data.length) {
            if ((data[pos] & 0xFF) != 0xFF) {
                return 1;
            }
            int marker = data[pos + 1] & 0xFF;
            if (marker == 0x01 || (marker >= 0xD0 && marker <= 0xD8)) {
                pos += 2;
                continue;
            }
            if (marker == 0xD9 || marker == 0xDA) {
                return 1;
            }
            int length = u16(data, pos + 2, false);
            int segmentEnd = pos + 2 + length;
            if (length < 2 || segmentEnd > data.length) {
                return 1;
            }
            if (marker == 0xE1 && isExifHeader(data, pos + 4, segmentEnd)) {
                return tiffOrientation(data, pos + 10, segmentEnd);
            }
            pos = segmentEnd;
        }
        return 1;
    }

    private static boolean isExifHeader(byte[] data, int start, int end) {
        return start + 6 <= end && data[start] == 'E' && data[start + 1] == 'x' && data[start + 2] == 'i'
                && data[start + 3] == 'f' && data[start + 4] == 0 && data[start + 5] == 0;
    }

    /** 在 TIFF 头里只看 IFD0 的 Orientation（0x0112）；越界即放弃 */
    private static int tiffOrientation(byte[] data, int start, int end) {
        if (start + 8 > end) {
            return 1;
        }
        boolean little;
        if (data[start] == 'I' && data[start + 1] == 'I') {
            little = true;
        } else if (data[start] == 'M' && data[start + 1] == 'M') {
            little = false;
        } else {
            return 1;
        }
        if (u16(data, start + 2, little) != 42) {
            return 1;
        }
        long ifdOffset = u32(data, start + 4, little);
        long ifd = start + ifdOffset;
        if (ifdOffset < 8 || ifd + 2 > end) {
            return 1;
        }
        int count = u16(data, (int) ifd, little);
        for (int i = 0; i < count; i++) {
            int entry = (int) ifd + 2 + i * 12;
            if (entry + 12 > end) {
                return 1;
            }
            int tag = u16(data, entry, little);
            int type = u16(data, entry + 2, little);
            long valueCount = u32(data, entry + 4, little);
            if (tag == 0x0112 && type == 3 && valueCount >= 1) {
                int value = u16(data, entry + 8, little);
                return value >= 1 && value <= 8 ? value : 1;
            }
        }
        return 1;
    }

    private static int u16(byte[] data, int index, boolean little) {
        int first = data[index] & 0xFF;
        int second = data[index + 1] & 0xFF;
        return little ? (second << 8) | first : (first << 8) | second;
    }

    private static long u32(byte[] data, int index, boolean little) {
        long value = 0;
        for (int i = 0; i < 4; i++) {
            long byteValue = data[index + i] & 0xFFL;
            value |= little ? byteValue << (8 * i) : byteValue << (8 * (3 - i));
        }
        return value;
    }
}