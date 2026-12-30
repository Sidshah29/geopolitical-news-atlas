package atlas.feed;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * A cursor over tab-separated rows that decodes only the columns it is asked for. Over half of every GKG row
 * is a word-count vector nobody here reads, so finding column edges in raw bytes and leaving the rest
 * undecoded is most of the difference between this and splitting strings.
 */
public final class Rows {
  private final InputStream in;
  private byte[] buffer = new byte[1 << 20];
  private int limit;
  private int next;
  private int[] edges = new int[32];
  private int columns;

  public Rows(InputStream in) {
    this.in = in;
  }

  /** Moves to the next row. Column {@code i} then spans {@code edges[i]} to {@code edges[i + 1] - 1}. */
  public boolean advance() throws IOException {
    int start = next;
    int at = start;
    columns = 0;
    edges[0] = start;
    while (true) {
      for (; at < limit; at++) {
        byte b = buffer[at];
        if (b > '\n' || (b != '\t' && b != '\n')) continue;
        if (columns + 2 > edges.length) edges = Arrays.copyOf(edges, edges.length * 2);
        edges[++columns] = at + 1;
        if (b == '\n') {
          next = at + 1;
          return true;
        }
      }
      int kept = limit - start;
      if (start > 0) {
        System.arraycopy(buffer, start, buffer, 0, kept);
        for (int i = 0; i <= columns; i++) edges[i] -= start;
        at -= start;
        start = 0;
        limit = kept;
      }
      if (limit == buffer.length) buffer = Arrays.copyOf(buffer, buffer.length * 2);
      int read = in.read(buffer, limit, buffer.length - limit);
      if (read < 0) {
        if (kept == 0) return false;
        edges[++columns] = limit + 1; // the last row may lack a newline
        next = limit;
        return true;
      }
      limit += read;
    }
  }

  public int columns() {
    return columns;
  }

  public String text(int column) {
    int from = edges[column];
    int to = edges[column + 1] - 1;
    if (to > from && buffer[to - 1] == '\r') to--;
    return new String(buffer, from, to - from, StandardCharsets.UTF_8);
  }
}
