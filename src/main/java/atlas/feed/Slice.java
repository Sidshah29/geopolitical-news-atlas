package atlas.feed;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/** One 15-minute file of the GDELT 2.0 feed: when it was cut, and which of the two streams it belongs to. */
public record Slice(LocalDateTime at, boolean translated) implements Comparable<Slice> {
  private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
  public static final Duration CADENCE = Duration.ofMinutes(15);

  public enum Table {
    GKG("gkg.csv"),
    MENTIONS("mentions.CSV");

    final String suffix;

    Table(String suffix) {
      this.suffix = suffix;
    }
  }

  public String fileName(Table table) {
    return STAMP.format(at) + (translated ? ".translation." : ".") + table.suffix + ".zip";
  }

  public static LocalDateTime parseStamp(CharSequence stamp) {
    return LocalDateTime.parse(stamp, STAMP);
  }

  /** Both streams at every step in {@code [from, to)}, oldest first. */
  public static List<Slice> range(LocalDateTime from, LocalDateTime to, Duration step) {
    if (step.isNegative() || step.isZero() || step.toSeconds() % CADENCE.toSeconds() != 0) {
      throw new IllegalArgumentException("step must be a positive multiple of 15 minutes: " + step);
    }
    List<Slice> slices = new ArrayList<>();
    for (LocalDateTime at = from; at.isBefore(to); at = at.plus(step)) {
      slices.add(new Slice(at, false));
      slices.add(new Slice(at, true));
    }
    return slices;
  }

  @Override
  public int compareTo(Slice other) {
    int byTime = at.compareTo(other.at);
    return byTime != 0 ? byTime : Boolean.compare(translated, other.translated);
  }
}
