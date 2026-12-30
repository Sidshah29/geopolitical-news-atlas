package atlas;

import atlas.feed.Article;
import atlas.feed.Feed;
import atlas.feed.GkgReader;
import atlas.feed.GkgReader.Tally;
import atlas.feed.Slice;
import atlas.geo.Focus;
import atlas.store.Warehouse;
import atlas.store.Warehouse.Entry;
import atlas.story.Hashing;
import atlas.story.Reprints;
import atlas.story.Stories;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.SQLException;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;

/**
 * Turns slices into warehouse rows. Files are fetched and parsed side by side, then folded into the clustering
 * state strictly in time order, so the outcome never depends on which download finished first.
 */
public final class Pipeline {
  private static final int MEMORY_HOURS = 48;
  private static final int AHEAD = 6; // slices held parsed in memory

  private record Parsed(Slice slice, List<Article> articles, Tally tally) {}

  private final Feed feed;
  private final Warehouse warehouse;
  private final Path checkpoint;
  private final Reprints reprints = new Reprints(MEMORY_HOURS);
  private final Stories stories;
  private final java.util.Map<Long, Integer> storyOf = new java.util.HashMap<>();
  private final Set<Slice> done;
  private Slice last;

  /** Resumes from the checkpoint, first undoing any slice that was stored after the checkpoint was taken. */
  public Pipeline(Feed feed, Warehouse warehouse, Path checkpoint, Stories.Settings settings) throws IOException, SQLException {
    this.feed = feed;
    this.warehouse = warehouse;
    this.checkpoint = checkpoint;
    this.stories = new Stories(settings);
    if (Files.exists(checkpoint)) {
      try (var in = new DataInputStream(new BufferedInputStream(Files.newInputStream(checkpoint), 1 << 16))) {
        last = new Slice(java.time.LocalDateTime.ofEpochSecond(in.readLong(), 0, ZoneOffset.UTC), in.readBoolean());
        reprints.read(in);
        stories.read(in);
      }
    }
    warehouse.rollBackTo(last);
    done = warehouse.slices();
    warehouse.query("SELECT id, story FROM articles", row -> storyOf.put(row.getLong(1), row.getInt(2)));
  }

  /** Ingests the slices not yet stored. Returns how many were added. */
  public int run(Collection<Slice> wanted, Consumer<String> log) throws IOException, SQLException, InterruptedException {
    // Clustering state only moves forward, so a gap in the past stays a gap.
    var todo = new ArrayDeque<>(wanted.stream()
        .filter(slice -> !done.contains(slice) && (last == null || slice.compareTo(last) > 0)).sorted().toList());
    int added = 0;
    try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
      var pending = new ArrayDeque<Future<Parsed>>();
      while (!todo.isEmpty() || !pending.isEmpty()) {
        while (pending.size() < AHEAD && !todo.isEmpty()) {
          Slice slice = todo.poll();
          pending.add(workers.submit(() -> parse(slice)));
        }
        Parsed parsed = pending.poll().get();
        if (parsed == null) continue; // GDELT has occasional holes
        List<Entry> entries = fold(parsed.articles);
        warehouse.append(parsed.slice, parsed.tally, entries);
        done.add(last = parsed.slice);
        added++;
        log.accept("%s  %,d articles, %,d stories open".formatted(
            parsed.slice.fileName(Slice.Table.GKG), entries.size(), stories.openStories()));
      }
    } catch (ExecutionException e) {
      throw new IOException("Ingest stopped after " + last, e.getCause());
    } finally {
      if (added > 0) save();
    }
    return added;
  }

  private Parsed parse(Slice slice) throws IOException, InterruptedException {
    var file = feed.fetch(slice, Slice.Table.GKG);
    if (file.isEmpty()) return null;
    List<Article> articles = new ArrayList<>();
    try (var in = Feed.open(file.get())) {
      return new Parsed(slice, articles, GkgReader.read(in, articles::add));
    }
  }

  private List<Entry> fold(List<Article> articles) {
    List<Entry> entries = new ArrayList<>(articles.size());
    Set<Long> fresh = new HashSet<>();
    for (Article article : articles) {
      long id = Hashing.of(article.url());
      if (storyOf.containsKey(id) || !fresh.add(id)) continue; // the same address, crawled again
      long hour = article.at().toEpochSecond(ZoneOffset.UTC) / 3600;
      OptionalLong original = reprints.original(article, id, hour);
      Integer known = original.isPresent() ? storyOf.get(original.getAsLong()) : null;
      int story = known != null ? known : stories.assign(article, hour);
      storyOf.put(id, story);
      entries.add(new Entry(id, article, Focus.DEFAULT.of(article.places()), original, story));
    }
    return entries;
  }

  private void save() throws IOException {
    Path partial = checkpoint.resolveSibling(checkpoint.getFileName() + ".part");
    try (var out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(partial), 1 << 16))) {
      out.writeLong(last.at().toEpochSecond(ZoneOffset.UTC));
      out.writeBoolean(last.translated());
      reprints.write(out);
      stories.write(out);
    }
    Files.move(partial, checkpoint, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
  }
}
