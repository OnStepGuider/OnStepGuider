/* Full-frame dark subtraction adapter for phd2_dark_compare.py. */
import com.beichen.guider.camera.FrameHub;
import com.beichen.guider.guide.DarkFrameManager;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;

public final class DarkFrameProbe {
    private static ByteBuffer read(String dir, String name) throws IOException {
        return ByteBuffer.wrap(Files.readAllBytes(Path.of(dir, name))).order(ByteOrder.nativeOrder());
    }

    public static void main(String[] args) throws IOException {
        var input = read(args[0], "frames.bin");
        var reference = read(args[0], "reference.bin");
        var manager = DarkFrameManager.INSTANCE;
        int frames = 0, pixels = 0;
        while (input.hasRemaining()) {
            int w = input.getInt(), h = input.getInt(), bits = input.getInt(), n = w * h;
            byte[] preview = new byte[n];
            short[] wide = bits == 0 ? null : new short[n];
            for (int i = 0; i < n; i++) {
                short value = input.getShort();
                if (wide != null) wide[i] = value;
                preview[i] = (byte) (bits == 0 ? value : value >>> 8);
            }
            var dark = ByteBuffer.allocate(bits == 0 ? n : 2 * n).order(ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < n; i++) {
                if (bits == 0) dark.put((byte) input.getShort());
                else dark.putShort(input.getShort());
            }
            var master = new DarkFrameManager.MasterDark(w, h, 1000, 20, 1, 5, dark.array(), 0L, bits, "", "");
            var frame = new FrameHub.Frame(preview, w, h, 0, 1, 256., 1., 0, wide, bits, "", null, null);
            manager.setCurrent(master, true);
            var result = manager.apply(frame, master.getKey());
            if (result == frame) throw new AssertionError("Dark correction skipped");
            for (int i = 0; i < n; i++) {
                int expected = Short.toUnsignedInt(reference.getShort());
                // PHD2 outputs 16-bit samples. Plain Y8 must saturate at the byte limit.
                if (bits == 0) expected = Math.min(255, expected);
                int actual = bits == 0 ? Byte.toUnsignedInt(result.getData()[i]) :
                    Short.toUnsignedInt(result.getWide()[i]);
                if (actual != expected) {
                    throw new AssertionError("frame=" + frames + " bits=" + bits + " pixel=" + i +
                        " expected=" + expected + " actual=" + actual);
                }
            }
            frames++;
            pixels += n;
        }
        if (reference.hasRemaining() || frames != 36 || pixels != 2373138)
            throw new AssertionError("Incomplete comparison");
        System.out.printf("Y8 and RAW8/10/12/14/16: %d frames, %d pixels, 0 mismatches%n", frames, pixels);
    }
}
