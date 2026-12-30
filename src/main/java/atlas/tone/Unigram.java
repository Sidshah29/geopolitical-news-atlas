package atlas.tone;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import java.io.IOException;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * SentencePiece unigram tokenisation: of all the ways to cut a word into known pieces, take the most probable,
 * by dynamic programming. Written out here because the alternative is a second native library for the sake of
 * one function. Agreement with the reference implementation is a test.
 */
final class Unigram {
  private static final int START = 0, END = 2, UNKNOWN = 3;
  private static final char SPACE = '\u2581';

  private record Piece(int id, float score) {}

  private final Map<String, Piece> pieces = new HashMap<>(1 << 19);
  private int longest;
  private float unknownScore;

  /** Reads the vocabulary from a Hugging Face {@code tokenizer.json}. */
  Unigram(Path tokenizer) throws IOException {
    float lowest = 0;
    try (JsonParser json = new JsonFactory().createParser(tokenizer.toFile())) {
      while (!(json.nextToken() == JsonToken.FIELD_NAME && json.currentName().equals("vocab"))) {
        if (json.currentToken() == null) throw new IOException("No vocabulary in " + tokenizer);
      }
      json.nextToken();
      for (int id = 0; json.nextToken() == JsonToken.START_ARRAY; id++) {
        json.nextToken();
        String text = json.getText();
        json.nextToken();
        float score = json.getFloatValue();
        json.nextToken();
        if (id > UNKNOWN && !text.equals("<mask>")) {
          pieces.put(text, new Piece(id, score));
          longest = Math.max(longest, text.length());
          lowest = Math.min(lowest, score);
        }
      }
    }
    unknownScore = lowest - 10;
  }

  /** Token ids with sentence markers, cut to {@code limit} by dropping from the end. */
  int[] encode(String text, int limit) {
    int[] ids = new int[limit];
    ids[0] = START;
    int n = 1;
    String clean = Normalizer.normalize(text, Normalizer.Form.NFKC).replaceAll("\\p{Cntrl}|[\\u200b-\\u200f\\u2060\\ufeff]", " ");
    for (String word : clean.strip().split("\\s+")) {
      if (word.isEmpty() || n >= limit - 1) break;
      n = encodeWord(SPACE + word, ids, n);
    }
    ids[n++] = END;
    return Arrays.copyOf(ids, n);
  }

  private int encodeWord(String word, int[] ids, int n) {
    int length = word.length();
    double[] best = new double[length + 1];
    int[] from = new int[length + 1];
    int[] id = new int[length + 1];
    Arrays.fill(best, Double.NEGATIVE_INFINITY);
    best[0] = 0;
    for (int start = 0; start < length; start += Character.charCount(word.codePointAt(start))) {
      int single = start + Character.charCount(word.codePointAt(start));
      boolean known = false;
      for (int end = single; end <= Math.min(length, start + longest); end++) {
        Piece piece = pieces.get(word.substring(start, end));
        if (piece == null) continue;
        known |= end == single;
        relax(best, from, id, start, end, piece.score, piece.id);
      }
      if (!known) relax(best, from, id, start, single, unknownScore, UNKNOWN);
    }
    int[] reversed = new int[length];
    int count = 0;
    for (int at = length; at > 0; at = from[at]) {
      // A run of unknown characters is one unknown token.
      if (id[at] != UNKNOWN || count == 0 || reversed[count - 1] != UNKNOWN) reversed[count++] = id[at];
    }
    while (count > 0 && n < ids.length - 1) ids[n++] = reversed[--count];
    return n;
  }

  private static void relax(double[] best, int[] from, int[] id, int start, int end, float score, int piece) {
    double total = best[start] + score;
    if (total <= best[end]) return;
    best[end] = total;
    from[end] = start;
    id[end] = piece;
  }
}
