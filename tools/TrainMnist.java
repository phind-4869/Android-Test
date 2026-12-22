import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;
import java.util.zip.GZIPInputStream;

/** Trains the network used by DigitNetwork. Run with Java 17 on the build runner. */
public class TrainMnist {
    private static final int INPUT = 784, HIDDEN = 64, CLASSES = 10;
    private final float[] w1 = new float[HIDDEN * INPUT], b1 = new float[HIDDEN];
    private final float[] w2 = new float[CLASSES * HIDDEN], b2 = new float[CLASSES];
    private final float[] hidden = new float[HIDDEN], probabilities = new float[CLASSES];
    private final float[] hiddenGradient = new float[HIDDEN];
    private final int[] positions = new int[INPUT];
    private final float[] values = new float[INPUT];
    private final Random random = new Random(42);

    private record Dataset(byte[] images, byte[] labels) {}

    private static DataInputStream open(Path path) throws IOException {
        return new DataInputStream(new GZIPInputStream(Files.newInputStream(path)));
    }

    private static Dataset load(Path directory, String prefix) throws IOException {
        try (DataInputStream images = open(directory.resolve(prefix + "-images-idx3-ubyte.gz"));
             DataInputStream labels = open(directory.resolve(prefix + "-labels-idx1-ubyte.gz"))) {
            if (images.readInt() != 2051 || labels.readInt() != 2049) throw new IOException("Invalid IDX format");
            int count = images.readInt();
            if (count != labels.readInt() || images.readInt() != 28 || images.readInt() != 28)
                throw new IOException("Invalid dataset dimensions");
            byte[] pixels = new byte[count * INPUT], targets = new byte[count];
            images.readFully(pixels);
            labels.readFully(targets);
            return new Dataset(pixels, targets);
        }
    }

    private TrainMnist() {
        for (int i = 0; i < w1.length; i++) w1[i] = (float) (random.nextGaussian() * Math.sqrt(2.0 / INPUT));
        for (int i = 0; i < w2.length; i++) w2[i] = (float) (random.nextGaussian() / Math.sqrt(HIDDEN));
    }

    private int forward(byte[] images, int sample) {
        int used = 0, start = sample * INPUT;
        for (int i = 0; i < INPUT; i++) {
            int pixel = images[start + i] & 255;
            if (pixel != 0) {
                positions[used] = i;
                values[used++] = pixel / 255f;
            }
        }
        for (int h = 0; h < HIDDEN; h++) {
            float sum = b1[h];
            int offset = h * INPUT;
            for (int i = 0; i < used; i++) sum += w1[offset + positions[i]] * values[i];
            hidden[h] = Math.max(0, sum);
        }
        float max = -Float.MAX_VALUE;
        for (int c = 0; c < CLASSES; c++) {
            float sum = b2[c];
            for (int h = 0; h < HIDDEN; h++) sum += w2[c * HIDDEN + h] * hidden[h];
            probabilities[c] = sum;
            max = Math.max(max, sum);
        }
        float total = 0;
        for (int c = 0; c < CLASSES; c++) {
            probabilities[c] = (float) Math.exp(probabilities[c] - max);
            total += probabilities[c];
        }
        for (int c = 0; c < CLASSES; c++) probabilities[c] /= total;
        return used;
    }

    private void update(Dataset data, int sample, float rate) {
        int used = forward(data.images, sample);
        int label = data.labels[sample] & 255;
        java.util.Arrays.fill(hiddenGradient, 0);
        for (int c = 0; c < CLASSES; c++) {
            float gradient = probabilities[c] - (c == label ? 1 : 0);
            for (int h = 0; h < HIDDEN; h++) {
                int index = c * HIDDEN + h;
                hiddenGradient[h] += gradient * w2[index];
                w2[index] -= rate * gradient * hidden[h];
            }
            b2[c] -= rate * gradient;
        }
        for (int h = 0; h < HIDDEN; h++) {
            if (hidden[h] <= 0) continue;
            float step = rate * hiddenGradient[h];
            b1[h] -= step;
            int offset = h * INPUT;
            for (int i = 0; i < used; i++) w1[offset + positions[i]] -= step * values[i];
        }
    }

    private float accuracy(Dataset data) {
        int correct = 0;
        for (int i = 0; i < data.labels.length; i++) {
            forward(data.images, i);
            int best = 0;
            for (int c = 1; c < CLASSES; c++) if (probabilities[c] > probabilities[best]) best = c;
            if (best == (data.labels[i] & 255)) correct++;
        }
        return 100f * correct / data.labels.length;
    }

    private void save(Path path) throws IOException {
        try (DataOutputStream out = new DataOutputStream(Files.newOutputStream(path))) {
            out.writeInt(0x4D4C5031);
            out.writeInt(HIDDEN);
            for (float[] array : new float[][] {w1, b1, w2, b2})
                for (float value : array) out.writeFloat(value);
        }
    }

    public static void main(String[] args) throws IOException {
        if (args.length != 2) throw new IllegalArgumentException("Expected dataset directory and output path");
        Path directory = Path.of(args[0]);
        Dataset train = load(directory, "train"), test = load(directory, "t10k");
        TrainMnist network = new TrainMnist();
        int[] order = new int[train.labels.length];
        for (int i = 0; i < order.length; i++) order[i] = i;
        float[] rates = {0.025f, 0.015f, 0.010f, 0.006f};
        for (float rate : rates) {
            for (int i = order.length - 1; i > 0; i--) {
                int j = network.random.nextInt(i + 1), tmp = order[i];
                order[i] = order[j];
                order[j] = tmp;
            }
            for (int sample : order) network.update(train, sample, rate);
        }
        System.out.printf(java.util.Locale.ROOT, "MNIST test accuracy: %.2f%%%n", network.accuracy(test));
        network.save(Path.of(args[1]));
    }
}
