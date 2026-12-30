package atlas.tone;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.LongBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionException;
import java.util.stream.IntStream;

/** XLM-RoBERTa sentiment, 8-bit, run in process. One model reads every language the feed carries. */
public final class ToneModel implements AutoCloseable {
  private static final String SOURCE =
      "https://huggingface.co/onnx-community/twitter-xlm-roberta-base-sentiment-ONNX/resolve/"
          + "3112e85dea04f0019bf01282916588e3c9dd9bc8/";
  /** Local name, path at the pinned revision, SHA-256. */
  private static final String[][] FILES = {
    {"tokenizer.json", "tokenizer.json", "b74659c780d49afad7a7b9799868f75cbd3014fb6c34956e85a793028d38094a"},
    {"model.onnx", "onnx/model_int8.onnx", "6c7c4e804129149d58eb1d11a576129f4270f46134dd074315b8aea05d178e20"},
  };
  private static final int PAD = 1, LIMIT = 96, BATCH = 16;

  /** Class probabilities. */
  public record Tone(float negative, float neutral, float positive) {
    /** From -1 (certainly negative) to 1 (certainly positive). */
    public float score() {
      return positive - negative;
    }
  }

  private final OrtEnvironment environment = OrtEnvironment.getEnvironment();
  private final OrtSession session;
  private final Unigram tokenizer;

  public ToneModel(Path directory) throws IOException, OrtException {
    tokenizer = new Unigram(directory.resolve("tokenizer.json"));
    var options = new OrtSession.SessionOptions();
    options.setIntraOpNumThreads(1); // score() runs batches side by side, which suits short texts better
    session = environment.createSession(directory.resolve("model.onnx").toString(), options);
  }

  /** Downloads whatever is missing (290 MB in all) and refuses any file that is not the pinned one. */
  public static void download(Path directory) throws IOException, InterruptedException {
    Files.createDirectories(directory);
    try (var http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build()) {
      for (String[] file : FILES) {
        Path target = directory.resolve(file[0]);
        if (Files.exists(target)) continue;
        Path partial = directory.resolve(file[0] + ".part");
        var response = http.send(HttpRequest.newBuilder(URI.create(SOURCE + file[1])).build(), HttpResponse.BodyHandlers.ofFile(partial));
        if (response.statusCode() != 200) throw new IOException("HTTP " + response.statusCode() + " for " + file[1]);
        String digest = sha256(partial);
        if (!digest.equals(file[2])) throw new IOException("Checksum mismatch for " + file[1] + ": " + digest);
        Files.move(partial, target, StandardCopyOption.ATOMIC_MOVE);
      }
    }
  }

  private static String sha256(Path file) throws IOException {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      try (var in = new DigestInputStream(Files.newInputStream(file), digest)) {
        in.skipNBytes(Files.size(file));
      }
      return HexFormat.of().formatHex(digest.digest());
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /** Tones in the order given. Texts of similar length are run together, so little time goes on padding. */
  public Tone[] score(List<String> texts) throws OrtException {
    int[][] tokens = texts.parallelStream().map(text -> tokenizer.encode(text, LIMIT)).toArray(int[][]::new);
    Integer[] order = new Integer[tokens.length];
    Arrays.setAll(order, i -> i);
    Arrays.sort(order, (a, b) -> tokens[a].length - tokens[b].length);
    Tone[] tones = new Tone[tokens.length];
    try {
      IntStream.range(0, Math.ceilDiv(order.length, BATCH)).parallel().forEach(batch -> run(tokens, order, batch * BATCH, tones));
    } catch (CompletionException e) {
      throw (OrtException) e.getCause();
    }
    return tones;
  }

  private void run(int[][] tokens, Integer[] order, int from, Tone[] tones) {
    int size = Math.min(BATCH, order.length - from);
    int width = tokens[order[from + size - 1]].length;
    long[] ids = new long[size * width];
    long[] mask = new long[size * width];
    Arrays.fill(ids, PAD);
    for (int row = 0; row < size; row++) {
      int[] encoded = tokens[order[from + row]];
      for (int i = 0; i < encoded.length; i++) {
        ids[row * width + i] = encoded[i];
        mask[row * width + i] = 1;
      }
    }
    long[] shape = {size, width};
    try (var idTensor = OnnxTensor.createTensor(environment, LongBuffer.wrap(ids), shape);
        var maskTensor = OnnxTensor.createTensor(environment, LongBuffer.wrap(mask), shape);
        var result = session.run(Map.of("input_ids", idTensor, "attention_mask", maskTensor))) {
      float[][] logits = (float[][]) result.get(0).getValue();
      for (int row = 0; row < size; row++) tones[order[from + row]] = softmax(logits[row]);
    } catch (OrtException e) {
      throw new CompletionException(e);
    }
  }

  int[] tokens(String text) {
    return tokenizer.encode(text, LIMIT);
  }

  private static Tone softmax(float[] z) {
    double max = Math.max(z[0], Math.max(z[1], z[2]));
    double a = Math.exp(z[0] - max), b = Math.exp(z[1] - max), c = Math.exp(z[2] - max);
    double sum = a + b + c;
    return new Tone((float) (a / sum), (float) (b / sum), (float) (c / sum));
  }

  @Override
  public void close() throws OrtException {
    session.close();
  }
}
