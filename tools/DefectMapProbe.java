/* Full-frame hot/cold defect comparison for phd2_defect_compare.py. */
import com.beichen.guider.camera.FrameHub;
import com.beichen.guider.guide.DarkFrameManager;
import com.beichen.guider.guide.DefectMapBuilder;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

public final class DefectMapProbe {
    private static ByteBuffer read(String dir, String name) throws IOException {
        return ByteBuffer.wrap(Files.readAllBytes(Path.of(dir, name))).order(ByteOrder.nativeOrder());
    }

    private static int[] indices(ByteBuffer input, int count) {
        int[] result = new int[count];
        for (int i = 0; i < count; i++) result[i] = input.getInt();
        Arrays.sort(result);
        return result;
    }

    private static void compare(String label, int[] expected, int[] actual) {
        if (!Arrays.equals(expected, actual))
            throw new AssertionError(label + " expected=" + Arrays.toString(expected) +
                " actual=" + Arrays.toString(actual));
    }

    public static void main(String[] args) throws IOException {
        var input = read(args[0], "frames.bin");
        var reference = read(args[0], "reference.bin");
        int frames = 0, pixels = 0, defects = 0, ties = 0;
        while (input.hasRemaining()) {
            int w = input.getInt(), h = input.getInt(), bits = input.getInt(), n = w * h;
            int hot = input.getInt(), cold = input.getInt();
            boolean paired = input.getInt() != 0;
            String label = "case=" + (frames + ties) + " bits=" + bits;
            var dark = ByteBuffer.allocate(bits == 0 ? n : 2 * n).order(ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < n; i++) {
                if (bits == 0) dark.put((byte) input.getShort());
                else dark.putShort(input.getShort());
            }
            byte[] preview = new byte[n];
            short[] wide = bits == 0 ? null : new short[n];
            for (int i = 0; i < n; i++) {
                short value = input.getShort();
                if (wide != null) wide[i] = value;
                preview[i] = (byte) (bits == 0 ? value : value >>> 8);
            }
            var master = new DarkFrameManager.MasterDark(w, h, 1000, 20, 1, 20, dark.array(),
                1L, bits, "probe", "test");
            var frame = new FrameHub.Frame(preview, w, h, 0L, 1L, 256., 1., 0, wide, bits, "probe", null, null);
            var map = DefectMapBuilder.INSTANCE.build(master, hot, cold);
            int nc = reference.getInt(), nh = reference.getInt();
            int[] expectedCold = indices(reference, nc), expectedHot = indices(reference, nh);
            if (paired) {
                // Upstream emits only the first of each equal-residual pair.
                compare(label + " upstream cold", new int[] {20*w + 10}, expectedCold);
                compare(label + " upstream hot", new int[] {10*w + 10}, expectedHot);
                expectedCold = new int[] {20*w + 10, 20*w + 20};
                expectedHot = new int[] {10*w + 10, 10*w + 20};
            }
            compare(label + " cold", expectedCold, map.getCold());
            compare(label + " hot", expectedHot, map.getHot());
            var result = map.correct(frame, master.getKey());
            for (int i = 0; i < n; i++) {
                int expected = Short.toUnsignedInt(reference.getShort());
                if (paired && (i == 20*w + 20 || i == 10*w + 20)) expected = bits == 0 ? 128 : 32768;
                int actual = bits == 0 ? Byte.toUnsignedInt(result.getData()[i]) :
                    Short.toUnsignedInt(result.getWide()[i]);
                if (actual != expected)
                    throw new AssertionError(label + " pixel=" + i + " expected=" + expected + " actual=" + actual);
                if (bits != 0 && Byte.toUnsignedInt(result.getData()[i]) != (expected >>> 8))
                    throw new AssertionError(label + " preview differed at " + i);
            }
            if (paired) ties++;
            else {
                frames++;
                pixels += n;
                defects += nc + nh;
            }
        }
        if (reference.hasRemaining() || frames != 180 || pixels != 1_537_290 || defects != 1980 || ties != 6)
            throw new AssertionError("Incomplete comparison");
        System.out.printf("Y8 and RAW8/10/12/14/16: %d frames, %d coordinates, %d pixels, 0 mismatches%n",
            frames, defects, pixels);
        System.out.printf("Equal-residual cases: %d passed, App repaired all 4 pixels, PHD2 repaired 2%n", ties);
    }
}
