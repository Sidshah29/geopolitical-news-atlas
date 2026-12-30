package atlas.story;

import atlas.feed.Article;
import atlas.feed.Article.Theme;
import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;

/**
 * Recognises copies of the same text without ever seeing the text. GDELT publishes the character offset of
 * every theme it finds, and the distances between neighbouring themes are a fingerprint of the prose: a wire
 * story keeps them wherever it is reprinted, whatever headline or page furniture is put around it.
 * Fingerprints are compared with MinHash and banded locality-sensitive hashing.
 */
public final class Reprints {
  private static final int BANDS = 12, ROWS = 4, SIGNATURE = BANDS * ROWS;
  private static final int MINIMUM_SHINGLES = 5;
  private static final double SAME = 0.6;

  private record Print(long article, int[] signature) {}

  private final int memoryHours;
  // Two generations of buckets: dropping the older one forgets everything past its time in one step.
  private Map<Long, Print> current = new HashMap<>();
  private Map<Long, Print> previous = new HashMap<>();
  private long generation = Long.MIN_VALUE;

  public Reprints(int memoryHours) {
    this.memoryHours = memoryHours;
  }

  /** The first article seen with this text, or empty if this one is new (and is now remembered). */
  public OptionalLong original(Article article, long id, long hour) {
    long now = Math.floorDiv(hour, memoryHours);
    if (now > generation) {
      previous = now == generation + 1 ? current : new HashMap<>();
      current = new HashMap<>();
      generation = now;
    }
    int[] signature = signature(article.themes());
    if (signature == null) return OptionalLong.empty();
    long[] buckets = buckets(signature);
    Print best = null;
    double bestMatch = SAME;
    for (long bucket : buckets) {
      for (Print candidate : new Print[] {current.get(bucket), previous.get(bucket)}) {
        if (candidate == null || candidate == best) continue;
        double match = similarity(signature, candidate.signature);
        if (match >= bestMatch) {
          best = candidate;
          bestMatch = match;
        }
      }
    }
    Print print = best == null ? new Print(id, signature) : best;
    for (long bucket : buckets) current.putIfAbsent(bucket, print);
    return best == null ? OptionalLong.empty() : OptionalLong.of(best.article);
  }

  static Set<Long> shingles(List<Theme> themes) {
    Theme[] sorted = themes.toArray(Theme[]::new);
    Arrays.sort(sorted, Comparator.comparingInt(Theme::offset).thenComparingLong(Theme::code));
    Set<Long> shingles = new HashSet<>();
    for (int i = 1; i < sorted.length; i++) {
      int gap = sorted[i].offset() - sorted[i - 1].offset();
      // Several themes can fire on one word; only movement through the text identifies it.
      if (gap > 0) shingles.add(Hashing.mix(sorted[i - 1].code() * 31 + sorted[i].code() + gap));
    }
    return shingles;
  }

  static int[] signature(List<Theme> themes) {
    Set<Long> shingles = shingles(themes);
    if (shingles.size() < MINIMUM_SHINGLES) return null;
    int[] signature = new int[SIGNATURE];
    Arrays.fill(signature, Integer.MAX_VALUE);
    for (long shingle : shingles) {
      int a = (int) shingle;
      int b = (int) (shingle >>> 32) | 1;
      for (int i = 0, h = a; i < SIGNATURE; i++, h += b) {
        int mixed = h * 0x9e3779b1;
        mixed ^= mixed >>> 15;
        if (mixed < signature[i]) signature[i] = mixed;
      }
    }
    return signature;
  }

  static double similarity(int[] a, int[] b) {
    int same = 0;
    for (int i = 0; i < SIGNATURE; i++) if (a[i] == b[i]) same++;
    return (double) same / SIGNATURE;
  }

  private static long[] buckets(int[] signature) {
    long[] buckets = new long[BANDS];
    for (int band = 0; band < BANDS; band++) {
      long hash = band + 1;
      for (int row = 0; row < ROWS; row++) hash = Hashing.mix(hash * 31 + signature[band * ROWS + row]);
      buckets[band] = hash;
    }
    return buckets;
  }

  public void write(DataOutput out) throws IOException {
    out.writeLong(generation);
    for (var buckets : List.of(current, previous)) {
      out.writeInt(buckets.size());
      for (var entry : buckets.entrySet()) {
        out.writeLong(entry.getKey());
        out.writeLong(entry.getValue().article);
        for (int value : entry.getValue().signature) out.writeInt(value);
      }
    }
  }

  public void read(DataInput in) throws IOException {
    generation = in.readLong();
    current = readBuckets(in);
    previous = readBuckets(in);
  }

  private static Map<Long, Print> readBuckets(DataInput in) throws IOException {
    Map<Long, Print> buckets = new HashMap<>();
    Map<Long, Print> shared = new HashMap<>();
    for (int left = in.readInt(); left > 0; left--) {
      long bucket = in.readLong();
      long article = in.readLong();
      int[] signature = new int[SIGNATURE];
      for (int i = 0; i < SIGNATURE; i++) signature[i] = in.readInt();
      buckets.put(bucket, shared.computeIfAbsent(article, id -> new Print(id, signature)));
    }
    return buckets;
  }
}
