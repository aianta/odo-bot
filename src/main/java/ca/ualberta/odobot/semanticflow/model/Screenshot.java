package ca.ualberta.odobot.semanticflow.model;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;

/**
 * A screenshot, kept as the encoded image it arrived as (a PNG from OdoX). A decoded 1280x867 RGBA screenshot takes about
 * 4.2 MiB of heap against about 115 KB encoded, and a task's timeline holds dozens of them, so the image is decoded only
 * when asked for.
 *
 * <p>{@link #getImage()} decodes on every call: fetch the image once and reuse it.</p>
 */
public class Screenshot {

    private static final Logger log = LoggerFactory.getLogger(Screenshot.class);

    private static final byte[] PNG_SIGNATURE = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'};

    private final byte[] encoded;

    public Screenshot(String base64){
        encoded = Base64.getDecoder().decode(base64);
    }

    /**
     * @param base64 a base64 encoded image, or null, e.g. when OdoX could not capture the tab.
     * @return the screenshot, or null if there is no image.
     */
    public static Screenshot fromBase64(String base64){
        return base64 == null ? null : new Screenshot(base64);
    }

    public BufferedImage crop(BoundingBox boundingBox){
        BufferedImage image = getImage();
        if(image==null){
            log.error("Cannot crop because image is null");
            return null;
        }
        BufferedImage croppedImage = image.getSubimage(
                boundingBox.getX(),
                boundingBox.getY(),
                boundingBox.getWidth(),
                boundingBox.getHeight()
        );
        return croppedImage;
    }

    /**
     * Decodes the screenshot. Each call decodes it again and returns a new image.
     *
     * @return the decoded image, or null if it cannot be read.
     */
    public BufferedImage getImage(){
        try(ByteArrayInputStream bais = new ByteArrayInputStream(encoded)) {
            BufferedImage image = ImageIO.read(bais);
            if(image == null){
                log.error("Error while reading screenshot image: no reader for its format");
            }
            return image;
        } catch (IOException e) {
            log.error("Error while reading screenshot image", e);
            return null;
        }
    }

    /**
     * @return the screenshot as a PNG: the bytes it arrived as if it is a PNG, otherwise the image re-encoded as one, or
     * null if it cannot be read.
     */
    public byte[] asBytes(){
        if(isPng()){
            return encoded.clone();
        }
        BufferedImage image = getImage();
        if(image==null){
            log.error("Cannot get image as bytes because image is null");
            return null;
        }

        try(ByteArrayOutputStream bos = new ByteArrayOutputStream()){
            ImageIO.write(image, "png", bos);
            bos.flush();
            return bos.toByteArray();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private boolean isPng(){
        return encoded.length >= PNG_SIGNATURE.length
                && Arrays.equals(encoded, 0, PNG_SIGNATURE.length, PNG_SIGNATURE, 0, PNG_SIGNATURE.length);
    }

    public File saveToPath(Path path){
        byte[] png = asBytes();
        if(png == null){
            log.error("Cannot save image to {} because image is null", path.toString());
            return null;
        }
        try{
            Files.write(path, png);
            return path.toFile();
        } catch (IOException e) {
            log.error("Error while saving screenshot!", e);
            return null;
        }
    }

    public static File saveToPath(BufferedImage tgtImage, Path path){
        if(tgtImage==null){
            log.error("Cannot save image to {} because image is null", path.toString());
            return null;
        }
        try{
            File fout = new File(path.toString());
            ImageIO.write(tgtImage, "png", fout);
            return fout;
        } catch (IOException e) {
            log.error("Error while saving screenshot!", e);
            return null;
        }
    }
}
