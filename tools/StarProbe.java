/* Numerical adapter for phd2_star_compare.py. Calls unmodified app debug classes. */
import com.beichen.guider.camera.FrameHub;
import com.beichen.guider.camera.astro.*;
import com.beichen.guider.guide.*;
import java.io.*;
import java.util.*;

public final class StarProbe {
    private static StarDetector detector(int limit) {
        StarDetector d = new StarDetector();
        d.setMinSnr(6);
        d.setMinHfd(1.5);
        d.setMaxHfd(10);
        d.setSaturation$app_debug(new StarSaturation(limit, 90, true));
        return d;
    }

    private static Star nearest(StarDetector d, FrameHub.Frame f) {
        return d.detect(f, Integer.MAX_VALUE, 0, 0, -1, -1, 1, null).stream()
            .filter(s -> Math.hypot(s.getX() - 48, s.getY() - 48) < 15)
            .min(Comparator.comparingDouble(s -> Math.hypot(s.getX() - 48, s.getY() - 48)))
            .orElse(null);
    }

    // Independent brightness steps. Use a stable history, then hold the new
    // measurement constant to distinguish temporary mass rejection from loss.
    private static String step(Star base, Star next, int width) {
        if (base == null || next == null) return "missing,NaN,NaN";
        MultiStarTracker tracker = new MultiStarTracker();
        tracker.setMultiStar(false);
        tracker.setMassCheckEnabled(true);
        tracker.setMassThreshold(0.5);
        tracker.register(List.of(base), base.getX(), base.getY(), width, width);
        for (int i = 0; i < 6; i++) tracker.track(List.of(base));
        HysteresisAlgorithm ra = new HysteresisAlgorithm(0.2, 0.1, 0.7);
        String first = "";
        for (int i = 1; i <= 12; i++) {
            TrackResult r = tracker.track(List.of(next));
            if (i == 1) first = !r.getPrimaryFound() ? "lost" : r.getClippingRejected() ? "clipped" :
                r.getMassRejected() ? "mass" : "used";
            if (r.getPrimaryFound() && !r.getMassRejected() && !r.getClippingRejected())
                return first + "," + i + "," + ra.result(r.getOffsetX());
        }
        return first + ",NaN,NaN";
    }

    public static void main(String[] args) throws IOException {
        int w = 96;
        var auto = detector(0);
        var full = detector(100);
        Star base = null;
        try (var input = new DataInputStream(new BufferedInputStream(new FileInputStream(args[0])))) {
            while (true) {
                int bits = input.read();
                if (bits < 0) break;
                boolean reference = input.readUnsignedByte() == 1;
                byte[] raw = new byte[w * w * (bits == 8 ? 1 : 2)];
                input.readFully(raw);
                var format = new AstroFormat(bits == 8 ? "RAW8" : "RAW16", bits > 8,
                    bits, WordAlignment.RIGHT, 1, null, null);
                var pixels = AstroFrameConverter.INSTANCE.guideLuma(raw, w, w, false, format);
                var frame = new FrameHub.Frame(pixels.getLuma(), w, w, 0, 1, 256.0, 1.0, 0,
                    pixels.getWide(), pixels.getWideBits(), "", pixels.getSourceWide(), null);
                Star s = nearest(auto, frame);
                Star t = nearest(full, frame);
                if (reference) base = s;
                String app = s == null ? "NaN,NaN,NaN,NaN,NaN,NaN" :
                    s.getX() + "," + s.getY() + "," + s.getMass() + "," + s.getSnr() + "," +
                    s.getHfd() + "," + (s.getSaturated() ? 1 : 0);
                String control = t == null ? "NaN,NaN,NaN" : t.getX() + "," + t.getY() + "," + t.getMass();
                System.out.println(app + "," + control + "," + step(base, s, w));
            }
        }
    }
}
