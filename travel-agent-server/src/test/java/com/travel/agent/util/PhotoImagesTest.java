package com.travel.agent.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 照片压缩 / 缩略图 / EXIF 方向的纯函数行为。
 *
 * <p>断言钉的是「像素的显示方向」与「生成物格式」，不是实现细节：竖拍图（Orientation=6/8）
 * 的缩略图必须按显示方向交换宽高；不可解码的输入必须原样返回而不是抛错。
 */
class PhotoImagesTest {

    private static byte[] jpegOf(int width, int height) throws IOException {
        return encode(paint(width, height, BufferedImage.TYPE_INT_RGB), "jpg");
    }

    private static byte[] pngOf(int width, int height) throws IOException {
        return encode(paint(width, height, BufferedImage.TYPE_INT_ARGB), "png");
    }

    private static BufferedImage paint(int width, int height, int type) {
        BufferedImage image = new BufferedImage(width, height, type);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setPaint(new GradientPaint(0, 0, Color.RED, width, height, Color.BLUE));
            graphics.fillRect(0, 0, width, height);
        } finally {
            graphics.dispose();
        }
        return image;
    }

    private static byte[] encode(BufferedImage image, String format) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, format, out);
        return out.toByteArray();
    }

    private static BufferedImage decode(byte[] bytes) throws IOException {
        return ImageIO.read(new ByteArrayInputStream(bytes));
    }

    /** 最小 JPEG 结构：SOI + APP1(Exif + 只含 Orientation 的 IFD0) + EOI；不要求可解码 */
    private static byte[] exifJpeg(int orientation, boolean little, int magic, int ifdOffset) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0xFF);
        out.write(0xD8);
        out.write(0xFF);
        out.write(0xE1);
        int length = 2 + 6 + 8 + 2 + 12 + 4;
        out.write((length >> 8) & 0xFF);
        out.write(length & 0xFF);
        out.writeBytes(new byte[]{'E', 'x', 'i', 'f', 0, 0});
        if (little) {
            out.write('I');
            out.write('I');
        } else {
            out.write('M');
            out.write('M');
        }
        write16(out, magic, little);
        write32(out, ifdOffset, little);
        write16(out, 1, little);
        write16(out, 0x0112, little);
        write16(out, 3, little);
        write32(out, 1, little);
        write16(out, orientation, little);
        write16(out, 0, little);
        write32(out, 0, little);
        out.write(0xFF);
        out.write(0xD9);
        return out.toByteArray();
    }

    private static byte[] exifJpeg(int orientation) {
        return exifJpeg(orientation, true, 42, 8);
    }

    private static void write16(ByteArrayOutputStream out, int value, boolean little) {
        if (little) {
            out.write(value & 0xFF);
            out.write((value >> 8) & 0xFF);
        } else {
            out.write((value >> 8) & 0xFF);
            out.write(value & 0xFF);
        }
    }

    private static void write32(ByteArrayOutputStream out, int value, boolean little) {
        if (little) {
            out.write(value & 0xFF);
            out.write((value >> 8) & 0xFF);
            out.write((value >> 16) & 0xFF);
            out.write((value >> 24) & 0xFF);
        } else {
            out.write((value >> 24) & 0xFF);
            out.write((value >> 16) & 0xFF);
            out.write((value >> 8) & 0xFF);
            out.write(value & 0xFF);
        }
    }

    @Test
    @DisplayName("缩略图命名：去掉原扩展名，加 thumb_ 前缀并统一 .jpg")
    void thumbnailNameNormalizesExtension() {
        assertThat(PhotoImages.thumbnailName("abc123.png")).isEqualTo("thumb_abc123.jpg");
        assertThat(PhotoImages.thumbnailName("abc123")).isEqualTo("thumb_abc123.jpg");
    }

    @Test
    @DisplayName("小图不重编码：原图字节原样保留，缩略图按长边 480 生成")
    void smallImageKeepsOriginalBytes() throws IOException {
        byte[] source = jpegOf(800, 600);

        PhotoImages.Processed processed = PhotoImages.process(source, ImageSignatures.JPEG);

        assertThat(processed.originalBytes()).isEqualTo(source);
        BufferedImage thumbnail = decode(processed.thumbnailBytes());
        assertThat(thumbnail.getWidth()).isEqualTo(480);
        assertThat(thumbnail.getHeight()).isEqualTo(360);
    }

    @Test
    @DisplayName("大 JPEG 按长边收到 2400：重编码后像素变小，缩略图保持比例")
    void largeJpegIsDownscaled() throws IOException {
        byte[] source = jpegOf(3000, 1500);

        PhotoImages.Processed processed = PhotoImages.process(source, ImageSignatures.JPEG);

        assertThat(processed.originalBytes()).isNotEqualTo(source);
        BufferedImage stored = decode(processed.originalBytes());
        assertThat(stored.getWidth()).isEqualTo(2400);
        assertThat(stored.getHeight()).isEqualTo(1200);
        BufferedImage thumbnail = decode(processed.thumbnailBytes());
        assertThat(thumbnail.getWidth()).isEqualTo(480);
        assertThat(thumbnail.getHeight()).isEqualTo(240);
    }

    @Test
    @DisplayName("PNG 原图不重编码（保住透明/动图形态），缩略图统一 JPEG")
    void pngKeepsOriginalButThumbnailsAsJpeg() throws IOException {
        byte[] source = pngOf(1000, 500);

        PhotoImages.Processed processed = PhotoImages.process(source, ImageSignatures.PNG);

        assertThat(processed.originalBytes()).isEqualTo(source);
        assertThat(processed.thumbnailBytes()[0] & 0xFF).isEqualTo(0xFF);
        assertThat(processed.thumbnailBytes()[1] & 0xFF).isEqualTo(0xD8);
    }

    @Test
    @DisplayName("小图缩略图不放大")
    void thumbnailDoesNotUpscale() throws IOException {
        BufferedImage thumbnail = decode(PhotoImages.thumbnail(jpegOf(200, 100)));
        assertThat(thumbnail.getWidth()).isEqualTo(200);
        assertThat(thumbnail.getHeight()).isEqualTo(100);
    }

    @Test
    @DisplayName("不可解码的输入：原样返回且不产缩略图，不抛错")
    void undecodableInputIsStoredAsIs() {
        byte[] garbage = {1, 2, 3, 4};

        PhotoImages.Processed processed = PhotoImages.process(garbage, ImageSignatures.PNG);

        assertThat(processed.originalBytes()).isEqualTo(garbage);
        assertThat(processed.thumbnailBytes()).isNull();
        assertThat(PhotoImages.thumbnail(garbage)).isNull();
    }

    @Test
    @DisplayName("EXIF Orientation 解析：1-8、大端、无 EXIF、非 JPEG 各自的行为")
    void exifOrientationParsing() {
        for (int orientation = 1; orientation <= 8; orientation++) {
            assertThat(PhotoImages.exifOrientation(exifJpeg(orientation))).isEqualTo(orientation);
        }
        assertThat(PhotoImages.exifOrientation(exifJpeg(6, false, 42, 8))).isEqualTo(6);

        // 没有 EXIF / 不是 JPEG：按 1（不旋转）
        assertThat(PhotoImages.exifOrientation(new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xD9}))
                .isEqualTo(1);
        assertThat(PhotoImages.exifOrientation(new byte[]{1, 2, 3})).isEqualTo(1);

        // 结构异常：头截断、魔数不对、IFD 偏移 < 8、Orientation 越界
        byte[] truncated = exifJpeg(6);
        assertThat(PhotoImages.exifOrientation(java.util.Arrays.copyOf(truncated, 12))).isEqualTo(1);
        assertThat(PhotoImages.exifOrientation(exifJpeg(6, true, 41, 8))).isEqualTo(1);
        assertThat(PhotoImages.exifOrientation(exifJpeg(6, true, 42, 0))).isEqualTo(1);
        assertThat(PhotoImages.exifOrientation(exifJpeg(0))).isEqualTo(1);
        assertThat(PhotoImages.exifOrientation(exifJpeg(9))).isEqualTo(1);
    }

    @Test
    @DisplayName("EXIF Orientation=8：缩略图按逆时针 90° 的显示方向交换宽高")
    void thumbnailAppliesExifRotation() throws IOException {
        byte[] source = withExif(jpegOf(1200, 600), 8);

        BufferedImage thumbnail = decode(PhotoImages.thumbnail(source));

        assertThat(thumbnail.getWidth()).isEqualTo(240);
        assertThat(thumbnail.getHeight()).isEqualTo(480);
    }

    private static byte[] withExif(byte[] jpeg, int orientation) {
        byte[] exif = exifJpeg(orientation);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(jpeg[0]);
        out.write(jpeg[1]);
        out.writeBytes(java.util.Arrays.copyOfRange(exif, 2, exif.length - 2));
        out.writeBytes(java.util.Arrays.copyOfRange(jpeg, 2, jpeg.length));
        return out.toByteArray();
    }
}