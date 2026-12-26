/* Adapter for phd2_controller_compare.py. Use the App's default controller settings. */
import com.beichen.guider.guide.*;
import java.io.*;

public final class ControllerProbe {
    public static void main(String[] args) throws IOException {
        GuideAlgorithm[] controllers = {
            new HysteresisAlgorithm(), new ResistSwitchAlgorithm(), new LowpassAlgorithm(),
            new Lowpass2Algorithm(), new ZFilterAlgorithm(), new ZFilterAlgorithm(0.1, 1.25)
        };
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in));
        PrintWriter out = new PrintWriter(System.out);
        for (String line; (line = in.readLine()) != null; ) {
            if (line.equals("reset")) {
                for (GuideAlgorithm c : controllers) c.reset();
                continue;
            }
            double input = Double.parseDouble(line);
            for (GuideAlgorithm c : controllers) {
                out.print(c.result(input));
                out.print(' ');
            }
            out.println();
        }
        out.flush();
    }
}
