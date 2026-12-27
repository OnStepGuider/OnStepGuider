/* Read the same mono samples as AutoFindReference.cpp and call the real debug classes. */
import com.beichen.guider.camera.FrameHub;
import com.beichen.guider.camera.astro.*;
import com.beichen.guider.guide.*;
import java.io.*;
import java.util.List;
import kotlin.Unit;

public final class AutoFindProbe {
    public static void main(String[] args) throws IOException {
        int w = 256, h = 192;
        StarDetector detector = new StarDetector();
        detector.setMinSnr(6);
        detector.setMinHfd(1.5);
        detector.setMaxHfd(10);
        try (var input = new DataInputStream(new BufferedInputStream(new FileInputStream(args[0])))) {
            for (int bits; (bits = input.read()) != -1;) {
                int bin = input.readUnsignedByte();
                int search = input.readUnsignedByte();
                int extra = input.readUnsignedByte();
                int count = input.readUnsignedByte();
                byte[] raw = new byte[w * h * (bits == 8 ? 1 : 2)];
                input.readFully(raw);
                var format = new AstroFormat(bits == 8 ? "RAW8" : "RAW16", bits > 8,
                    bits, WordAlignment.RIGHT, 1, null, null);
                var pixels = AstroFrameConverter.INSTANCE.guideLuma(raw, w, h, false, format);
                var frame = new FrameHub.Frame(pixels.getLuma(), w, h, 0, 1, 256.0, 1.0, 0,
                    pixels.getWide(), pixels.getWideBits(), "", pixels.getSourceWide(), null);
                var result = Phd2AutoFind.INSTANCE.find(frame, detector, search, extra, 1.0, bin,
                    null, null, () -> Unit.INSTANCE);
                if (result.getPrimary() != null) {
                    List<Star> stars = result.groupFor(result.getPrimary(), count);
                    for (Star star : stars) {
                        if (star.getSaturated() || star.getClippedCore()) throw new AssertionError("unsafe lock");
                        System.out.print(star.getX() + "," + star.getY() + ",0 ");
                    }
                }
                System.out.println();
            }
        }
    }
}
