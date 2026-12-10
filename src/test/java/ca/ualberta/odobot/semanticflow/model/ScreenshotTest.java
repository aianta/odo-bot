package ca.ualberta.odobot.semanticflow.model;

import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A screenshot keeps the image it arrived as, encoded, and decodes it only when asked.
 */
class ScreenshotTest {

    private static byte[] encode(int width, int height, String format) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setColor(Color.ORANGE);
        g.fillRect(0, 0, width / 2, height);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, format, out));
        return out.toByteArray();
    }

    private static BoundingBox box(int x, int y, int width, int height) {
        return new BoundingBox(new JsonObject().put("x", x).put("y", y).put("width", width).put("height", height)
                .put("top", y).put("bottom", y + height).put("left", x).put("right", x + width));
    }

    private static String base64(byte[] bytes) {
        return Base64.getEncoder().encodeToString(bytes);
    }

    @Test
    void aPngIsDecodedOnDemandAndItsBytesAreKeptAsTheyArrived() throws IOException {
        byte[] png = encode(40, 30, "png");
        Screenshot screenshot = new Screenshot(base64(png));

        BufferedImage image = screenshot.getImage();
        assertEquals(40, image.getWidth());
        assertEquals(30, image.getHeight());
        assertEquals(Color.ORANGE.getRGB(), image.getRGB(5, 5));
        assertNotSame(image, screenshot.getImage(), "each call decodes anew, nothing is cached");
        assertArrayEquals(png, screenshot.asBytes(), "the PNG as it arrived, not re-encoded");
    }

    @Test
    void anImageInAnotherFormatIsReturnedAsAPng() throws IOException {
        Screenshot screenshot = new Screenshot(base64(encode(20, 10, "jpg")));

        BufferedImage roundTrip = ImageIO.read(new ByteArrayInputStream(screenshot.asBytes()));
        assertEquals(20, roundTrip.getWidth());
        assertEquals((byte) 0x89, screenshot.asBytes()[0]);
        assertEquals('P', screenshot.asBytes()[1]);
    }

    @Test
    void bytesThatAreNoImageHaveNoImage() {
        Screenshot screenshot = new Screenshot(base64("not an image".getBytes()));

        assertNull(screenshot.getImage());
        assertNull(screenshot.asBytes());
        assertNull(screenshot.crop(box(0, 0, 1, 1)));
    }

    @Test
    void noBase64MeansNoScreenshot() {
        assertNull(Screenshot.fromBase64(null));
    }

    @Test
    void cropAndSaveWorkFromTheEncodedImage(@TempDir Path dir) throws IOException {
        byte[] png = encode(40, 30, "png");
        Screenshot screenshot = new Screenshot(base64(png));

        BufferedImage crop = screenshot.crop(box(25, 0, 10, 10));
        assertEquals(10, crop.getWidth());
        assertNotEquals(Color.ORANGE.getRGB(), crop.getRGB(1, 1), "the crop is from the right half");

        Path file = dir.resolve("shot.png");
        assertNotNull(screenshot.saveToPath(file));
        assertArrayEquals(png, Files.readAllBytes(file));
    }
}
