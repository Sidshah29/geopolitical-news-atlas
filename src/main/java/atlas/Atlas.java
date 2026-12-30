package atlas;

import atlas.eval.Evaluation;
import atlas.feed.Feed;
import atlas.feed.Slice;
import atlas.serve.Server;
import atlas.serve.Views;
import atlas.store.Warehouse;
import atlas.story.Stories;
import atlas.tone.ToneModel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** The command line. */
public final class Atlas {
  private static final String USAGE =
      """
      atlas ingest   --from 2025-05-01 --to 2025-05-15 [--step 120]   fetch, read, cluster and store a window (step in minutes)
      atlas score    [--limit N]                                      read the tone of stored headlines; resumes where it stopped
      atlas serve    [--port 8080] [--live]                           the atlas and its API; --live follows GDELT every 15 minutes
      atlas export   [--to directory]                                 write the same data as static files
      atlas evaluate <name>...   one or more of reader, phantoms, focus, homes, reprints, stories, tone, adjustment

      Every command takes --data directory (default: data).""";

  private static final int LIVE_HEADLINES = 4096;

  private Atlas() {}

  public static void main(String[] args) throws Exception {
    if (args.length == 0 || args[0].endsWith("help")) {
      System.out.println(USAGE);
      return;
    }
    Map<String, String> options = options(args);
    Path data = Path.of(options.getOrDefault("data", "data"));
    try (var warehouse = new Warehouse(data.resolve("atlas.duckdb"))) {
      Feed feed = new Feed(data.resolve("raw"));
      switch (args[0]) {
        case "ingest" -> {
          var slices = Slice.range(LocalDate.parse(options.get("from")).atStartOfDay(), LocalDate.parse(options.get("to")).atStartOfDay(),
              Duration.ofMinutes(Long.parseLong(options.getOrDefault("step", "120"))));
          long start = System.nanoTime();
          int added = pipeline(feed, warehouse, data).run(slices, System.out::println);
          System.out.printf("%d slices added in %.1f s%n", added, (System.nanoTime() - start) / 1e9);
        }
        case "score" -> score(warehouse, data, Long.parseLong(options.getOrDefault("limit", String.valueOf(Long.MAX_VALUE))));
        case "serve" -> serve(feed, warehouse, data, Integer.parseInt(options.getOrDefault("port", "8080")), options.containsKey("live"));
        case "export" -> export(warehouse, Path.of(options.getOrDefault("to", "src/main/resources/web/data")));
        case "evaluate" -> {
          var evaluation = new Evaluation(feed, warehouse, data);
          for (int i = 1; i < args.length && !args[i].startsWith("--"); i++) evaluation.run(args[i]);
        }
        default -> throw new IllegalArgumentException("Unknown command: " + args[0] + "\n\n" + USAGE);
      }
    }
  }

  private static Pipeline pipeline(Feed feed, Warehouse warehouse, Path data) throws Exception {
    return new Pipeline(feed, warehouse, data.resolve("checkpoint.bin"), Stories.Settings.DEFAULT);
  }

  /**
   * Reads the tone of every located original not yet read. Article ids are hashes, so working through them in
   * order means a run stopped half way has scored an even sample of the window, not its first days.
   */
  static void score(Warehouse warehouse, Path data, long limit) throws Exception {
    record Headline(long id, String text) {}
    List<Headline> waiting = warehouse.query("""
        SELECT id, headline FROM articles WHERE reprint_of IS NULL AND id IN (SELECT article FROM focus)
        AND id NOT IN (SELECT article FROM tone) ORDER BY id LIMIT ?""", row -> new Headline(row.getLong(1), row.getString(2)), limit);
    if (waiting.isEmpty()) return;
    ToneModel.download(data.resolve("model"));
    try (var model = new ToneModel(data.resolve("model"))) {
      long start = System.nanoTime();
      for (int from = 0; from < waiting.size(); from += 2048) {
        var chunk = waiting.subList(from, Math.min(waiting.size(), from + 2048));
        var tones = model.score(chunk.stream().map(Headline::text).toList());
        float[] scores = new float[tones.length];
        for (int i = 0; i < scores.length; i++) scores[i] = tones[i].score();
        warehouse.appendTone(chunk.stream().mapToLong(Headline::id).toArray(), scores);
        int done = from + chunk.size();
        System.out.printf("%,d of %,d headlines, %.0f per second%n", done, waiting.size(), done / ((System.nanoTime() - start) / 1e9));
      }
    }
  }

  /** Live, the page opens as soon as there is a map; tone follows, a bounded batch of headlines each round. */
  private static void serve(Feed feed, Warehouse warehouse, Path data, int port, boolean live) throws Exception {
    var server = new Server(new Views(warehouse, live), port);
    if (!live) {
      server.refresh();
      System.out.println("http://localhost:" + server.start());
      Thread.currentThread().join();
    }
    var pipeline = pipeline(feed, warehouse, data);
    for (boolean started = false; ; Thread.sleep(Duration.ofMinutes(1))) {
      LocalDateTime newest = feed.latest(true); // the translated stream is always the later of the two
      if (newest.isAfter(feed.latest(false))) newest = feed.latest(false);
      LocalDateTime from = newest.minusHours(started ? 2 : 6);
      int added = pipeline.run(Slice.range(from, newest.plus(Slice.CADENCE), Slice.CADENCE), System.out::println);
      if (added > 0 || !started) server.refresh();
      if (!started) System.out.println("http://localhost:" + server.start());
      if (added > 0 || !started) {
        score(warehouse, data, LIVE_HEADLINES);
        server.refresh();
      }
      started = true;
    }
  }

  private static void export(Warehouse warehouse, Path directory) throws Exception {
    Files.createDirectories(directory);
    var views = new Views(warehouse, false);
    Server.JSON.writeValue(directory.resolve("atlas.json").toFile(), views.atlas());
    Server.JSON.writeValue(directory.resolve("stories.json").toFile(), views.stories(Server.STORIES, null, null));
  }

  private static Map<String, String> options(String[] args) {
    Map<String, String> options = new TreeMap<>();
    for (int i = 1; i < args.length; i++) {
      if (!args[i].startsWith("--")) continue;
      boolean valued = i + 1 < args.length && !args[i + 1].startsWith("--");
      options.put(args[i].substring(2), valued ? args[++i] : "");
    }
    return options;
  }
}
