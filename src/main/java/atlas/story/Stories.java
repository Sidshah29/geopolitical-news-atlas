package atlas.story;

import atlas.feed.Article;
import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Groups articles into stories in one pass, as they arrive. Each article joins the most similar live story or
 * starts a new one. Similarity is the cosine between what the article and the story mention, plus a bonus for
 * shared headline words. The two are kept apart because words can only be evidence for a match: in one cosine,
 * a Turkish headline would count against a Spanish story merely for being Turkish. An inverted index over each
 * article's few most telling terms keeps the work to a handful of candidates however many stories are open.
 */
public final class Stories {
  /**
   * @param threshold similarity needed to join a story, chosen on the first week by {@code atlas evaluate stories}
   * @param damping how much evidence an article must bring before its similarity counts in full
   * @param wordBonus what identical headline wording adds to the similarity
   * @param memoryHours how long a story stays open without a new article
   */
  public record Settings(double threshold, double damping, double wordBonus, int memoryHours, Set<Terms.Kind> kinds) {
    public static final Settings DEFAULT = new Settings(0.45, 300, 0.5, 48, Set.of(Terms.Kind.values()));
  }

  private static final int KEPT = 48; // terms per article, of mentions and of words alike
  private static final int PROBES = 8; // of those, how many are indexed and looked up
  private static final int CROWDED = 1500; // an index entry this long says nothing about which story it is
  private static final int RETRIEVED = 400; // candidates looked up
  private static final int SCORED = 40; // candidates compared in full
  private static final int CENTROID = 160;

  private static final class Story {
    final int id;
    LongMap centroid = new LongMap(KEPT);
    final LongMap indexed = new LongMap(PROBES);
    double mentionNorm; // both squared
    double wordNorm;
    long lastHour;

    Story(int id) {
      this.id = id;
    }
  }

  private static final class Postings {
    int[] stories = new int[4];
    int size;

    void add(int story) {
      if (size == stories.length) stories = Arrays.copyOf(stories, size * 2);
      stories[size++] = story;
    }
  }

  /** Unit vectors over mentions and over words, laid end to end, each with its heaviest terms first. */
  private record Vector(long[] terms, float[] weights, int mentions) {
    boolean isProbe(int i) {
      return i < mentions ? i < PROBES : i < mentions + PROBES;
    }
  }

  private final Settings settings;
  private final Map<Integer, Story> open = new HashMap<>();
  private final Map<Long, Postings> index = new HashMap<>();
  private int nextId;
  private float[] overlap = new float[1024]; // scratch space by story id, all zero between calls
  private long sweptHour = Long.MIN_VALUE;

  // Document frequencies that fade with the same half-life as stories. Rather than shrink every count each
  // hour, new observations are added at a growing scale and counts are divided by it when read.
  private LongMap frequency = new LongMap(1 << 16);
  private double documents;
  private long scaleHour = Long.MIN_VALUE;
  private double scale = 1;

  public Stories(Settings settings) {
    this.settings = settings;
  }

  /** The story this article belongs to. Articles must arrive in time order. */
  public int assign(Article article, long hour) {
    fade(hour);
    Vector vector = vector(Terms.of(article, settings.kinds));
    Story best = null;
    double bestScore = settings.threshold;
    for (Story story : candidates(vector)) {
      double score = similarity(vector, story) * Math.exp(-Math.max(0, hour - story.lastHour) / (double) settings.memoryHours);
      if (score > bestScore || (score == bestScore && best != null && story.id < best.id)) {
        best = story;
        bestScore = score;
      }
    }
    if (best == null) open.put(nextId, best = new Story(nextId++));
    best.lastHour = Math.max(best.lastHour, hour);
    absorb(best, vector);
    return best.id;
  }

  public int openStories() {
    return open.size();
  }

  /** Stories sharing the most telling terms, which come first. Scoring in full is the slow part, so few get it. */
  private List<Story> candidates(Vector vector) {
    if (overlap.length < nextId) overlap = Arrays.copyOf(overlap, Math.max(nextId, overlap.length * 2));
    List<Story> found = new ArrayList<>();
    for (int p = 0; p < vector.terms.length; p++) {
      Postings postings = vector.isProbe(p) ? index.get(vector.terms[p]) : null;
      if (postings == null) continue;
      for (int i = 0; i < postings.size; i++) {
        int id = postings.stories[i];
        if (overlap[id] == 0) {
          Story story = found.size() < RETRIEVED ? open.get(id) : null;
          if (story == null) continue;
          found.add(story);
        }
        overlap[id] += vector.weights[p];
      }
    }
    if (found.size() > SCORED) {
      found.sort((a, b) -> overlap[a.id] != overlap[b.id] ? Float.compare(overlap[b.id], overlap[a.id]) : b.id - a.id);
    }
    for (int p = 0; p < vector.terms.length; p++) {
      Postings postings = vector.isProbe(p) ? index.get(vector.terms[p]) : null;
      if (postings != null) for (int i = 0; i < postings.size; i++) overlap[postings.stories[i]] = 0;
    }
    return found.size() > SCORED ? found.subList(0, SCORED) : found;
  }

  private Vector vector(LongMap counts) {
    documents += scale;
    counts.forEach((term, count) -> frequency.add(term, (float) scale));
    record Weighted(long term, float weight) {}
    List<Weighted> mentions = new ArrayList<>();
    List<Weighted> words = new ArrayList<>();
    counts.forEach((term, count) -> {
      double rarity = Math.log(1 + documents / frequency.get(term));
      var kind = Terms.Kind.of(term);
      (kind == Terms.Kind.WORD ? words : mentions).add(new Weighted(term, (float) (kind.weight * (1 + Math.log(count)) * rarity)));
    });
    List<Weighted> all = new ArrayList<>();
    int split = 0;
    for (var block : List.of(mentions, words)) {
      block.sort((a, b) -> a.weight != b.weight ? Float.compare(b.weight, a.weight) : Long.compare(a.term, b.term));
      var kept = block.subList(0, Math.min(KEPT, block.size()));
      double norm = Math.sqrt(settings.damping + kept.stream().mapToDouble(w -> (double) w.weight * w.weight).sum());
      for (Weighted w : kept) all.add(new Weighted(w.term, (float) (w.weight / norm)));
      if (block == mentions) split = all.size();
    }
    long[] terms = new long[all.size()];
    float[] weights = new float[all.size()];
    for (int i = 0; i < terms.length; i++) {
      terms[i] = all.get(i).term;
      weights[i] = all.get(i).weight;
    }
    return new Vector(terms, weights, split);
  }

  private double similarity(Vector vector, Story story) {
    double mentions = 0;
    double words = 0;
    for (int i = 0; i < vector.terms.length; i++) {
      double product = vector.weights[i] * story.centroid.get(vector.terms[i]);
      if (i < vector.mentions) mentions += product;
      else words += product;
    }
    return (mentions == 0 ? 0 : mentions / Math.sqrt(story.mentionNorm))
        + (words == 0 ? 0 : settings.wordBonus * words / Math.sqrt(story.wordNorm));
  }

  private void absorb(Story story, Vector vector) {
    for (int i = 0; i < vector.terms.length; i++) {
      double after = story.centroid.add(vector.terms[i], vector.weights[i]);
      double before = after - vector.weights[i];
      double growth = after * after - before * before;
      if (i < vector.mentions) story.mentionNorm += growth;
      else story.wordNorm += growth;
    }
    if (story.centroid.size() > 2 * CENTROID) {
      float cutoff = story.centroid.cutoff(CENTROID);
      LongMap trimmed = new LongMap(CENTROID);
      story.mentionNorm = 0;
      story.wordNorm = 0;
      story.centroid.forEach((term, weight) -> {
        if (weight < cutoff) return;
        trimmed.add(term, weight);
        double square = (double) weight * weight;
        if (Terms.Kind.of(term) == Terms.Kind.WORD) story.wordNorm += square;
        else story.mentionNorm += square;
      });
      story.centroid = trimmed;
    }
    for (int i = 0; i < vector.terms.length; i++) {
      long term = vector.terms[i];
      if (!vector.isProbe(i) || story.indexed.contains(term)) continue;
      Postings postings = index.computeIfAbsent(term, t -> new Postings());
      if (postings.size >= CROWDED) continue;
      postings.add(story.id);
      story.indexed.add(term, 1);
    }
  }

  private void fade(long hour) {
    if (scaleHour == Long.MIN_VALUE) scaleHour = hour;
    if (hour > scaleHour) {
      scale *= Math.exp((double) (hour - scaleHour) / settings.memoryHours);
      scaleHour = hour;
    }
    if (hour < sweptHour + settings.memoryHours / 4) return;
    sweptHour = hour;
    open.values().removeIf(story -> hour - story.lastHour > settings.memoryHours);
    index.values().removeIf(postings -> {
      int live = 0;
      for (int i = 0; i < postings.size; i++) if (open.containsKey(postings.stories[i])) postings.stories[live++] = postings.stories[i];
      postings.size = live;
      return live == 0;
    });
    LongMap rescaled = new LongMap(frequency.size() / 2);
    float shrink = (float) (1 / scale);
    frequency.forEach((term, count) -> {
      if (count * shrink > 0.05f) rescaled.add(term, count * shrink);
    });
    frequency = rescaled;
    documents *= shrink;
    scale = 1;
  }

  public void write(DataOutput out) throws IOException {
    out.writeInt(nextId);
    out.writeLong(sweptHour);
    out.writeLong(scaleHour);
    out.writeDouble(scale);
    out.writeDouble(documents);
    frequency.write(out);
    out.writeInt(open.size());
    for (Story story : open.values()) {
      out.writeInt(story.id);
      out.writeLong(story.lastHour);
      out.writeDouble(story.mentionNorm);
      out.writeDouble(story.wordNorm);
      story.centroid.write(out);
      story.indexed.write(out);
    }
  }

  public void read(DataInput in) throws IOException {
    nextId = in.readInt();
    sweptHour = in.readLong();
    scaleHour = in.readLong();
    scale = in.readDouble();
    documents = in.readDouble();
    frequency = LongMap.read(in);
    open.clear();
    index.clear();
    for (int left = in.readInt(); left > 0; left--) {
      Story story = new Story(in.readInt());
      story.lastHour = in.readLong();
      story.mentionNorm = in.readDouble();
      story.wordNorm = in.readDouble();
      story.centroid = LongMap.read(in);
      LongMap.read(in).forEach((term, one) -> {
        story.indexed.add(term, one);
        index.computeIfAbsent(term, t -> new Postings()).add(story.id);
      });
      open.put(story.id, story);
    }
  }
}
