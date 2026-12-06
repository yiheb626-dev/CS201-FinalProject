import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;

/** Decodes an uploaded image and prepares bounded copies for local storage or preview. */
final class PhotoFiles {
    private PhotoFiles() {}

    static BufferedImage importPhoto(Path path) throws IOException {
        if (Files.size(path) > 30L * 1024 * 1024) {
            throw new IOException("Choose an image under 30 MB.");
        }
        try (var input = ImageIO.createImageInputStream(path.toFile())) {
            if (input == null) throw new IOException("Could not open the image.");
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw new IOException("Choose a JPEG or PNG photo.");
            var reader = readers.next();
            try {
                String format = reader.getFormatName();
                boolean jpeg = "JPEG".equalsIgnoreCase(format);
                if (!jpeg && !"PNG".equalsIgnoreCase(format)) throw new IOException("Choose a JPEG or PNG photo.");
                reader.setInput(input, false, !jpeg);
                int largest = Math.max(reader.getWidth(0), reader.getHeight(0));
                if (largest > 30_000) throw new IOException("Choose a smaller image.");
                int orientation = jpeg ? JpegOrientation.read(reader) : 1;
                // Subsample at decode time so a high-resolution photo consumes less heap memory.
                int subsampling = Math.max(1, largest / 1400);
                ImageReadParam read = reader.getDefaultReadParam();
                read.setSourceSubsampling(subsampling, subsampling, 0, 0);
                BufferedImage resized = fit(reader.read(0, read), 1400, 1400);
                return JpegOrientation.apply(resized, orientation);
            } finally {
                reader.dispose();
            }
        }
    }

    /** Fits within both bounds without upscaling. A white background flattens transparency for JPEG. */
    static BufferedImage fit(BufferedImage image, int maxWidth, int maxHeight) {
        double scale = Math.min(1.0, Math.min((double) maxWidth / image.getWidth(),
                (double) maxHeight / image.getHeight()));
        int width = Math.max(1, (int) Math.round(scale * image.getWidth()));
        int height = Math.max(1, (int) Math.round(scale * image.getHeight()));
        BufferedImage fitted = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = fitted.createGraphics();
        graphics.setColor(Color.WHITE);
        graphics.fillRect(0, 0, width, height);
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        graphics.drawImage(image, 0, 0, width, height, null);
        graphics.dispose();
        return fitted;
    }
}
