import java.awt.Graphics2D;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import javax.imageio.ImageReader;
import javax.imageio.metadata.IIOMetadataNode;

/** Reads the JPEG EXIF orientation and applies it before the image is saved without metadata. */
final class JpegOrientation {
    private static final String JPEG_METADATA = "javax_imageio_jpeg_image_1.0";
    private static final byte[] EXIF_PREFIX = {'E', 'x', 'i', 'f', 0, 0};
    private static final int ORIENTATION_TAG = 0x0112;
    private static final int TIFF_SHORT = 3;
    private static final int IFD_ENTRY_BYTES = 12;

    private JpegOrientation() {}

    static int read(ImageReader reader) {
        try {
            var metadata = reader.getImageMetadata(0);
            if (metadata == null || !JPEG_METADATA.equals(metadata.getNativeMetadataFormatName())) return 1;
            var root = (IIOMetadataNode) metadata.getAsTree(JPEG_METADATA);
            var markers = root.getElementsByTagName("unknown");
            for (int i = 0; i < markers.getLength(); i++) {
                var marker = (IIOMetadataNode) markers.item(i);
                // Java exposes JPEG APP1 (0xE1) segments as unknown markers. APP1 may also carry XMP.
                if ("225".equals(marker.getAttribute("MarkerTag")) && marker.getUserObject() instanceof byte[] data
                        && data.length >= EXIF_PREFIX.length + 8
                        && Arrays.equals(data, 0, EXIF_PREFIX.length, EXIF_PREFIX, 0, EXIF_PREFIX.length)) {
                    return readExif(data);
                }
            }
        } catch (IOException ignored) {
            // Metadata is optional. Let the decoder decide whether the image pixels can be read.
        }
        return 1;
    }

    private static int readExif(byte[] data) {
        // EXIF offsets are relative to the TIFF header immediately after the signature.
        ByteBuffer tiff = ByteBuffer.wrap(data, EXIF_PREFIX.length, data.length - EXIF_PREFIX.length).slice();
        switch (tiff.getShort(0)) {
            case 0x4949 -> tiff.order(ByteOrder.LITTLE_ENDIAN);
            case 0x4d4d -> tiff.order(ByteOrder.BIG_ENDIAN);
            default -> { return 1; }
        }
        int offset = tiff.getInt(4);
        if (tiff.getShort(2) != 42 || offset < 8 || offset > tiff.limit() - 2) return 1;
        int count = Short.toUnsignedInt(tiff.getShort(offset));
        int firstEntry = offset + 2;
        if (count > (tiff.limit() - firstEntry) / IFD_ENTRY_BYTES) return 1;
        for (int i = 0; i < count; i++) {
            int entry = firstEntry + i * IFD_ENTRY_BYTES;
            if (tiff.getShort(entry) == ORIENTATION_TAG && tiff.getShort(entry + 2) == TIFF_SHORT
                    && tiff.getInt(entry + 4) == 1) {
                int value = tiff.getShort(entry + 8);
                return value >= 1 && value <= 8 ? value : 1;
            }
        }
        return 1;
    }

    static BufferedImage apply(BufferedImage image, int orientation) {
        if (orientation == 1) return image;
        int width = image.getWidth();
        int height = image.getHeight();
        AffineTransform transform = switch (orientation) {
            case 2 -> new AffineTransform(-1, 0, 0, 1, width, 0); // Flip horizontally.
            case 3 -> new AffineTransform(-1, 0, 0, -1, width, height); // Rotate 180 degrees.
            case 4 -> new AffineTransform(1, 0, 0, -1, 0, height); // Flip vertically.
            case 5 -> new AffineTransform(0, 1, 1, 0, 0, 0); // Transpose.
            case 6 -> new AffineTransform(0, 1, -1, 0, height, 0); // Rotate 90 degrees clockwise.
            case 7 -> new AffineTransform(0, -1, -1, 0, height, width); // Reflect along the other diagonal.
            case 8 -> new AffineTransform(0, -1, 1, 0, 0, width); // Rotate 90 degrees counterclockwise.
            default -> throw new IllegalArgumentException("Invalid EXIF orientation: " + orientation);
        };
        boolean swapsAxes = orientation >= 5;
        BufferedImage upright = new BufferedImage(swapsAxes ? height : width, swapsAxes ? width : height,
                BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = upright.createGraphics();
        try {
            graphics.drawImage(image, transform, null);
        } finally {
            graphics.dispose();
        }
        return upright;
    }
}
