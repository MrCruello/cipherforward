package org.cipherforward.desktop;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;

import javax.imageio.ImageIO;

/** Build-time helper: writes the application icon as a Windows .ico file. */
final class IconWriter {
    private IconWriter() {
    }

    public static void main(String[] args) throws IOException {
        int[] sizes = {16, 24, 32, 48, 256};
        byte[][] images = new byte[sizes.length][];
        int total = 6 + 16 * sizes.length;
        for (int i = 0; i < sizes.length; i++) {
            ByteArrayOutputStream png = new ByteArrayOutputStream();
            ImageIO.write((BufferedImage) MainWindow.icon(sizes[i]), "png", png);
            images[i] = png.toByteArray();
            total += images[i].length;
        }
        ByteBuffer ico = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN);
        ico.putShort((short) 0).putShort((short) 1).putShort((short) sizes.length);
        int offset = 6 + 16 * sizes.length;
        for (int i = 0; i < sizes.length; i++) {
            byte size = (byte) (sizes[i] == 256 ? 0 : sizes[i]);
            ico.put(size).put(size).put((byte) 0).put((byte) 0).putShort((short) 1).putShort((short) 32)
                .putInt(images[i].length).putInt(offset);
            offset += images[i].length;
        }
        for (byte[] image : images) {
            ico.put(image);
        }
        Path out = Path.of(args[0]);
        Files.createDirectories(out.toAbsolutePath().getParent());
        Files.write(out, ico.array());
    }
}
