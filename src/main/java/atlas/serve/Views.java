package atlas.serve;

import atlas.geo.Countries;
import atlas.geo.Outlets;
import atlas.stats.AdjustedTone;
import atlas.stats.Surprise;
import atlas.store.Corpus;
import atlas.store.Warehouse;
import atlas.story.Terms;
import java.sql.SQLException;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * What the atlas shows, computed from the warehouse. The live server and the published snapshot both get their
 * data here, so they cannot disagree. Attention is counted in independent reports: a wire story printed by
 * forty papers is one report, and an article about three countries is a third of a report for each.
 */
public final class Views {
  private static final int MAX_BUCKETS = 180;
  private static final int BOOTSTRAPS = 200;
  private static final int BASELINE_DAYS = 3; // fewer days than this make no baseline
  private static final double SURGE = 1.25;

  public record CountryView(String iso3, int numeric, String name, double lat, double lon, float[] foreign, float[] domestic,
      double foreignReports, double domesticReports, double scoredReports, Double plainTone, Double tone, Double toneLow, Double toneHigh) {}

  public record Surge(String iso3, String day, double observed, double expected, double supported, Integer story, String headline) {}

  public record Coverage(String from, String to, int slices, long articles, long reports, long located, long scored, long outlets,
      long languages, long stories, int bucketHours, boolean live) {}

  public record AtlasView(Coverage coverage, List<String> buckets, List<CountryView> countries, List<Surge> surges) {}

  public record Source(String headline, String url, String outlet, String language) {}

  public record StoryView(int id, String headline, long articles, long reports, long outlets, long languages, String first, String last,
      Double tone, Map<String, Double> countries, Map<Integer, Integer> series, List<Source> sources) {}

  private final Warehouse warehouse;
  private final boolean live;

  public Views(Warehouse warehouse, boolean live) {
    this.warehouse = warehouse;
    this.live = live;
  }

  public AtlasView atlas() throws SQLException {
    prepareHomes();
    var coverage = coverage();
    LocalDateTime from = LocalDateTime.parse(coverage.from);
    int hours = coverage.bucketHours;
    int buckets = (int) (Duration.between(from, LocalDateTime.parse(coverage.to)).toHours() / hours) + 1;
    Map<String, float[][]> series = new HashMap<>();
    warehouse.query("""
        SELECT country, date_diff('hour', ?::TIMESTAMP, seen) // %d AS bucket, sum(share) FILTER (home <> country),
               sum(share) FILTER (home = country), sum(share) FILTER (score IS NOT NULL)
        FROM articles JOIN focus f ON f.article = id JOIN homes USING (outlet) LEFT JOIN tone t ON t.article = id
        WHERE reprint_of IS NULL GROUP BY ALL""".formatted(hours), row -> {
          float[][] s = series.computeIfAbsent(row.getString(1), k -> new float[3][buckets]);
          for (int i = 0; i < 3; i++) s[i][row.getInt(2)] = hundredths(row.getDouble(3 + i));
          return null;
        }, from.toString());

    var corpus = Corpus.load(warehouse, "model");
    float[] weight = new float[corpus.data().size()];
    java.util.Arrays.fill(weight, 1);
    Map<String, double[]> tones = new HashMap<>();
    if (weight.length > 0) {
      double[] plain = AdjustedTone.plainMeans(corpus.data(), weight);
      var fit = Corpus.ESTIMATOR.fit(corpus.data(), weight);
      var intervals = Corpus.ESTIMATOR.bootstrap(corpus.data(), BOOTSTRAPS, 1);
      for (int c = 0; c < plain.length; c++) {
        tones.put(corpus.countries().get(c), new double[] {plain[c], fit.mean() + fit.country()[c], intervals[c].low(), intervals[c].high()});
      }
    }
    List<CountryView> countries = new ArrayList<>();
    for (var country : Countries.all()) {
      float[][] s = series.get(country.iso3());
      if (s == null) continue;
      double[] t = tones.get(country.iso3());
      countries.add(new CountryView(country.iso3(), country.numeric(), country.name(), country.lat(), country.lon(), s[0], s[1],
          hundredths(sum(s[0])), hundredths(sum(s[1])), hundredths(sum(s[2])), t == null ? null : thousandths(t[0]), t == null ? null : thousandths(t[1]),
          t == null ? null : thousandths(t[2]), t == null ? null : thousandths(t[3])));
    }
    countries.sort(Comparator.comparingDouble(CountryView::foreignReports).reversed());
    List<String> stamps = new ArrayList<>();
    for (int i = 0; i < buckets; i++) stamps.add(from.plusHours((long) i * hours).toString());
    return new AtlasView(coverage, stamps, countries, surges());
  }

  private Coverage coverage() throws SQLException {
    record Span(LocalDateTime from, LocalDateTime to, int slices) {}
    Span span = warehouse.one("SELECT min(seen), max(seen), count(*) FROM slices",
        row -> new Span(row.getObject(1, LocalDateTime.class), row.getObject(2, LocalDateTime.class), row.getInt(3)));
    if (span.slices == 0) throw new IllegalStateException("The warehouse is empty: run `atlas ingest` first");
    long total = Duration.between(span.from, span.to).toHours() + 1;
    int hours = 1;
    for (int choice : new int[] {1, 2, 3, 6, 12, 24}) {
      hours = choice;
      if (total / choice < MAX_BUCKETS) break;
    }
    int bucketHours = hours;
    return warehouse.one("""
        SELECT count(*), count(*) FILTER (reprint_of IS NULL), (SELECT count(DISTINCT article) FROM focus), (SELECT count(*) FROM tone),
               count(DISTINCT outlet), count(DISTINCT language), count(DISTINCT story) FROM articles""",
        row -> new Coverage(span.from.toString(), span.to.toString(), span.slices, row.getLong(1), row.getLong(2), row.getLong(3),
            row.getLong(4), row.getLong(5), row.getLong(6), row.getLong(7), bucketHours, live));
  }

  private void prepareHomes() throws SQLException {
    warehouse.execute("DELETE FROM homes");
    warehouse.appendHomes(Outlets.homes(warehouse));
  }

  /** Country-days on which foreign coverage rose above its level over all earlier days, strongest first. */
  private List<Surge> surges() throws SQLException {
    TreeMap<LocalDate, Map<String, Double>> days = new TreeMap<>();
    warehouse.query("""
        SELECT seen::DATE, country, sum(share) FROM articles JOIN focus ON article = id JOIN homes USING (outlet)
        WHERE reprint_of IS NULL AND home <> country GROUP BY ALL""",
        row -> days.computeIfAbsent(row.getObject(1, LocalDate.class), k -> new HashMap<>()).put(row.getString(2), row.getDouble(3)));
    Map<String, Double> before = new HashMap<>();
    double beforeTotal = 0;
    int seen = 0;
    List<Surge> surges = new ArrayList<>();
    for (var day : days.entrySet()) {
      double total = day.getValue().values().stream().mapToDouble(Double::doubleValue).sum();
      if (seen++ >= BASELINE_DAYS) {
        for (var entry : day.getValue().entrySet()) {
          double expected = total * before.getOrDefault(entry.getKey(), 0.0) / beforeTotal;
          double supported = Surprise.supported(entry.getValue(), expected);
          if (supported >= SURGE) surges.add(surge(entry.getKey(), day.getKey(), entry.getValue(), expected, supported));
        }
      }
      day.getValue().forEach((country, reports) -> before.merge(country, reports, Double::sum));
      beforeTotal += total;
    }
    surges.sort(Comparator.comparingDouble(Surge::supported).reversed());
    return surges;
  }

  private Surge surge(String country, LocalDate day, double observed, double expected, double supported) throws SQLException {
    var top = warehouse.query("""
        SELECT story FROM articles JOIN focus ON article = id JOIN homes USING (outlet)
        WHERE reprint_of IS NULL AND home <> country AND country = ? AND seen::DATE = ?::DATE GROUP BY story ORDER BY sum(share) DESC, story LIMIT 1""",
        row -> row.getInt(1), country, day.toString());
    Integer story = top.isEmpty() ? null : top.getFirst();
    return new Surge(country, day.toString(), hundredths(observed), hundredths(expected), hundredths(supported), story,
        story == null ? null : headline(sources(story)));
  }

  /** The most widely carried stories, optionally about one country or matching some words. */
  public List<StoryView> stories(int limit, String country, String words) throws SQLException {
    List<Object> parameters = new ArrayList<>();
    parameters.add(coverage().from);
    String filter = "";
    if (country != null) {
      filter += " AND story IN (SELECT story FROM articles JOIN focus ON article = id WHERE country = ? AND share >= 0.5)";
      parameters.add(country);
    }
    if (words != null) {
      filter += " AND story IN (SELECT story FROM articles WHERE contains(lower(headline), lower(?)))";
      parameters.add(words);
    }
    parameters.add(limit);
    var coverage = coverage();
    List<StoryView> stories = warehouse.query("""
          SELECT story, count(*) AS articles, count(*) FILTER (reprint_of IS NULL) AS reports, count(DISTINCT outlet) AS outlets,
                 count(DISTINCT language) AS languages, min(seen) AS first, max(seen) AS last, avg(score) AS tone,
                 histogram(date_diff('hour', ?::TIMESTAMP, seen) // %d) AS series
          FROM articles LEFT JOIN tone ON article = id WHERE true %s
          GROUP BY story HAVING count(DISTINCT outlet) > 1 ORDER BY outlets DESC, story LIMIT ?""".formatted(coverage.bucketHours, filter), row -> {
          Map<Integer, Integer> series = new TreeMap<>();
          ((Map<?, ?>) row.getObject(9)).forEach((bucket, n) -> series.put(((Number) bucket).intValue(), ((Number) n).intValue()));
          double tone = row.getDouble(8);
          boolean scored = !row.wasNull();
          return new StoryView(row.getInt(1), null, row.getLong(2), row.getLong(3), row.getLong(4), row.getLong(5),
              row.getObject(6, LocalDateTime.class).toString(), row.getObject(7, LocalDateTime.class).toString(),
              scored ? thousandths(tone) : null, Map.of(), series, List.of());
        }, parameters.toArray());
    List<StoryView> complete = new ArrayList<>();
    for (StoryView s : stories) {
      var sources = sources(s.id);
      complete.add(new StoryView(s.id, headline(sources), s.articles, s.reports, s.outlets, s.languages, s.first, s.last, s.tone,
          countriesOf(s.id), s.series, spread(sources)));
    }
    return complete;
  }

  private Map<String, Double> countriesOf(int story) throws SQLException {
    Map<String, Double> countries = new LinkedHashMap<>();
    warehouse.query("""
        SELECT country, sum(share) / (SELECT count(DISTINCT id) FROM articles JOIN focus ON article = id WHERE story = $1) AS part
        FROM articles JOIN focus ON article = id WHERE story = $1 GROUP BY country HAVING part >= 0.05 ORDER BY part DESC, country LIMIT 5""",
        row -> countries.put(row.getString(1), hundredths(row.getDouble(2)) * 1.0), story);
    return countries;
  }

  private List<Source> sources(int story) throws SQLException {
    return warehouse.query("""
        SELECT headline, url, outlet, language FROM articles WHERE story = ? AND reprint_of IS NULL ORDER BY id LIMIT 300""",
        row -> new Source(row.getString(1), row.getString(2), row.getString(3), row.getString(4)), story);
  }

  /** The headline that shares most words with the story's others, in English where there is a choice. */
  private static String headline(List<Source> sources) {
    var english = sources.stream().filter(s -> s.language.equals("eng")).toList();
    var candidates = english.isEmpty() ? sources : english;
    Map<String, Integer> common = new HashMap<>();
    for (Source source : candidates) for (String word : Terms.words(source.headline)) common.merge(word, 1, Integer::sum);
    return candidates.stream().map(Source::headline).max(Comparator.comparingDouble((String headline) -> {
      Set<String> words = Terms.words(headline);
      return words.stream().mapToDouble(common::get).sum() / (words.size() + 4.0);
    }).thenComparing(Comparator.naturalOrder())).orElse("");
  }

  /** Up to six sources, one per outlet, taking a new language whenever there is one. */
  private static List<Source> spread(List<Source> sources) {
    List<Source> chosen = new ArrayList<>();
    Set<String> languages = new HashSet<>(), outlets = new HashSet<>();
    for (Source s : sources) if (chosen.size() < 6 && languages.add(s.language) && outlets.add(s.outlet)) chosen.add(s);
    for (Source s : sources) if (chosen.size() < 6 && outlets.add(s.outlet)) chosen.add(s);
    chosen.sort(Comparator.comparing((Source s) -> !s.language.equals("eng")).thenComparing(Source::language));
    return Collections.unmodifiableList(chosen);
  }

  private static double sum(float[] values) {
    double sum = 0;
    for (float value : values) sum += value;
    return sum;
  }

  private static float hundredths(double value) {
    return Math.round(value * 100) / 100f;
  }

  private static double thousandths(double value) {
    return Math.round(value * 1000) / 1000.0;
  }
}
