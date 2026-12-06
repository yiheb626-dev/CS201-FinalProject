import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;

/** Standalone regression checks. Pass a scratch directory as the only argument. */
public final class PhotoFilesTest {
    private static final Color[] CORNERS = {Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW};

    public static void main(String[] args) throws IOException {
        Path folder = Files.createDirectories(Path.of(args[0]));
        BufferedImage source = sample();
        ByteArrayOutputStream encoded = new ByteArrayOutputStream();
        check(ImageIO.write(source, "jpeg", encoded), "Missing JPEG writer");
        byte[] jpeg = encoded.toByteArray();

        int[][] expectedCorners = {
                {0, 1, 2, 3}, {1, 0, 3, 2}, {3, 2, 1, 0}, {2, 3, 0, 1},
                {0, 2, 1, 3}, {2, 0, 3, 1}, {3, 1, 2, 0}, {1, 3, 0, 2}
        };
        for (int orientation = 1; orientation <= 8; orientation++) {
            for (ByteOrder order : new ByteOrder[]{ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN}) {
                Path path = folder.resolve("orientation-" + orientation + "-" + order + ".jpg");
                Files.write(path, withExif(jpeg, orientation, order, 8));
                BufferedImage photo = PhotoFiles.importPhoto(path);
                check(photo.getWidth() == (orientation > 4 ? 40 : 60)
                                && photo.getHeight() == (orientation > 4 ? 60 : 40),
                        "Incorrect dimensions for orientation " + orientation + " (" + order + ")");
                checkCorners(photo, expectedCorners[orientation - 1], "orientation " + orientation + " (" + order + ")");
            }
        }

        Path misleadingExtension = folder.resolve("actual-jpeg.png");
        Files.write(misleadingExtension, jpeg);
        checkCorners(PhotoFiles.importPhoto(misleadingExtension), expectedCorners[0], "JPEG without EXIF");
        Path badOffset = folder.resolve("invalid-metadata.jpg");
        Files.write(badOffset, withExif(jpeg, 6, ByteOrder.LITTLE_ENDIAN, -1));
        checkCorners(PhotoFiles.importPhoto(badOffset), expectedCorners[0], "JPEG with invalid orientation metadata");

        for (String format : new String[]{"gif", "bmp"}) {
            Path path = folder.resolve("actual-" + format + ".png");
            check(ImageIO.write(source, format, path.toFile()), "Missing " + format + " writer");
            try {
                PhotoFiles.importPhoto(path);
                throw new AssertionError("Accepted " + format + " with a .png extension");
            } catch (IOException expected) {
                check(expected.getMessage().contains("JPEG or PNG"), "Unexpected format error: " + expected);
            }
        }

        Path png = folder.resolve("transparent.png");
        check(ImageIO.write(new BufferedImage(1600, 800, BufferedImage.TYPE_INT_ARGB), "png", png.toFile()),
                "Missing PNG writer");
        BufferedImage imported = PhotoFiles.importPhoto(png);
        check(imported.getWidth() == 1400 && imported.getHeight() == 700, "PNG did not resize proportionally");
        check(imported.getRGB(0, 0) == Color.WHITE.getRGB(), "PNG transparency did not flatten to white");
        System.out.println("Photo import passed (eight EXIF orientations in both byte orders, malformed EXIF, "
                + "format checking, and transparent PNG resizing).");
    }

    private static BufferedImage sample() {
        BufferedImage source = new BufferedImage(60, 40, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = source.createGraphics();
        for (int i = 0; i < CORNERS.length; i++) {
            graphics.setColor(CORNERS[i]);
            graphics.fillRect(i % 2 * 30, i / 2 * 20, 30, 20);
        }
        graphics.dispose();
        return source;
    }

    private static byte[] withExif(byte[] jpeg, int orientation, ByteOrder order, int directoryOffset)
            throws IOException {
        ByteBuffer tiff = ByteBuffer.allocate(26).order(order);
        tiff.putShort((short) (order == ByteOrder.LITTLE_ENDIAN ? 0x4949 : 0x4d4d));
        tiff.putShort((short) 42).putInt(directoryOffset).putShort((short) 1);
        tiff.putShort((short) 0x0112).putShort((short) 3).putInt(1);
        tiff.putShort((short) orientation).putShort((short) 0).putInt(0);

        var bytes = new ByteArrayOutputStream();
        // The encoder writes JFIF APP0 immediately after SOI. Keep it first in one fixture
        // and omit it in the other to exercise both JFIF and EXIF-first JPEGs.
        int afterJfif = 4 + (Byte.toUnsignedInt(jpeg[4]) << 8) + Byte.toUnsignedInt(jpeg[5]);
        int prefixLength = order == ByteOrder.BIG_ENDIAN ? afterJfif : 2;
        try (var output = new DataOutputStream(bytes)) {
            output.write(jpeg, 0, prefixLength);
            output.writeShort(0xffe1);
            output.writeShort(2 + 6 + tiff.capacity());
            output.write(new byte[]{'E', 'x', 'i', 'f', 0, 0});
            output.write(tiff.array());
            output.write(jpeg, afterJfif, jpeg.length - afterJfif);
        }
        return bytes.toByteArray();
    }

    private static void checkCorners(BufferedImage photo, int[] expected, String description) {
        for (int i = 0; i < expected.length; i++) {
            int x = i % 2 == 0 ? 4 : photo.getWidth() - 5;
            int y = i / 2 == 0 ? 4 : photo.getHeight() - 5;
            Color pixel = new Color(photo.getRGB(x, y));
            Color color = CORNERS[expected[i]];
            check(Math.abs(pixel.getRed() - color.getRed()) < 35
                            && Math.abs(pixel.getGreen() - color.getGreen()) < 35
                            && Math.abs(pixel.getBlue() - color.getBlue()) < 35,
                    "Incorrect corner " + i + " for " + description);
        }
    }

    private static void check(boolean condition, String failure) {
        if (!condition) throw new AssertionError(failure);
    }
}
