package atlas.eval;

import atlas.feed.Article;
import atlas.feed.Feed;
import atlas.feed.GkgReader;
import atlas.feed.Slice;
import atlas.geo.Countries;
import atlas.geo.Focus;
import atlas.geo.Outlets;
import atlas.stats.AdjustedTone;
import atlas.store.Corpus;
import atlas.store.Warehouse;
import atlas.story.Hashing;
import atlas.story.Reprints;
import atlas.story.Stories;
import atlas.story.Terms;
import atlas.story.Terms.Kind;
import atlas.tone.ToneModel;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.stream.IntStream;

/**
 * The measurements behind every number in the write-up. Choices are made on the first week of the study window
 * and scored on the second; each evaluation writes one JSON file to {@code docs/results}.
 */
public final class Evaluation {
  private static final LocalDateTime SPLIT = LocalDate.parse("2025-05-08").atStartOfDay();

  private final Feed feed;
  private final Warehouse warehouse;
  private final Path data;

  public Evaluation(Feed feed, Warehouse warehouse, Path data) {
    this.feed = feed;
    this.warehouse = warehouse;
    this.data = data;
  }

  public void run(String name) throws Exception {
    Map<String, Object> result = switch (name) {
      case "reader" -> reader();
      case "phantoms" -> phantoms();
      case "focus" -> focus();
      case "homes" -> homes();
      case "reprints" -> reprints();
      case "stories" -> stories();
      case "tone" -> tone();
      case "adjustment" -> adjustment();
      default -> throw new IllegalArgumentException("Unknown evaluation: " + name);
    };
    var json = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    Path file = Files.createDirectories(Path.of("docs/results")).resolve(name + ".json");
    Files.writeString(file, json.writeValueAsString(result).replace("\r\n", "\n") + "\n");
    System.out.println(Files.readString(file));
  }

  private List<Slice> slices() throws Exception {
    return warehouse.slices().stream().sorted().toList();
  }

  // --- Reading speed -------------------------------------------------------------------------------------------

  /** The byte-level reader against the obvious one: BufferedReader and split. Decompression is excluded. */
  private Map<String, Object> reader() throws Exception {
    List<byte[]> files = new ArrayList<>();
    for (Slice slice : slices().stream().filter(s -> s.at().getHour() == 12).limit(8).toList()) {
      try (var in = Feed.open(feed.fetch(slice, Slice.Table.GKG).orElseThrow())) {
        files.add(in.readAllBytes());
      }
    }
    double megabytes = files.stream().mapToLong(f -> f.length).sum() / 1e6;
    double[] ours = new double[7];
    double[] naive = new double[7];
    long[] rows = new long[2];
    for (int round = -3; round < 7; round++) { // three rounds to warm up
      long t0 = System.nanoTime();
      rows[0] = 0;
      for (byte[] file : files) {
        var cursor = new atlas.feed.Rows(new java.io.ByteArrayInputStream(file));
        while (cursor.advance()) if (!cursor.text(4).isEmpty() && cursor.text(26) != null) rows[0]++;
      }
      long t1 = System.nanoTime();
      rows[1] = 0;
      for (byte[] file : files) {
        var lines = new BufferedReader(new InputStreamReader(new java.io.ByteArrayInputStream(file), StandardCharsets.UTF_8));
        for (String line; (line = lines.readLine()) != null; ) if (!line.split("\t", -1)[4].isEmpty()) rows[1]++;
      }
      long t2 = System.nanoTime();
      if (round >= 0) {
        ours[round] = megabytes / ((t1 - t0) / 1e9);
        naive[round] = megabytes / ((t2 - t1) / 1e9);
      }
    }
    return ordered("megabytes", round(megabytes, 1), "rows", rows[0], "naive_rows", rows[1],
        "reader_mb_per_s", round(median(ours), 0), "split_mb_per_s", round(median(naive), 0));
  }

  // --- Countries that exist only in translation ----------------------------------------------------------------

  /** How often each phantom country is named in its language, against every other translated language. */
  private Map<String, Object> phantoms() throws Exception {
    record Sheet(Map<String, Integer> articles, Map<String, Integer> mentions) {}
    var translated = slices().stream().filter(Slice::translated).toList();
    var sheets = translated.parallelStream().map(slice -> {
      var sheet = new Sheet(new HashMap<>(), new HashMap<>());
      try (var in = Feed.open(feed.fetch(slice, Slice.Table.GKG).orElseThrow())) {
        var rows = new atlas.feed.Rows(in);
        while (rows.advance()) {
          if (rows.columns() < 27 || !rows.text(25).startsWith("srclc:")) continue;
          String language = rows.text(25).substring(6, 9);
          sheet.articles.merge(language, 1, Integer::sum);
          Set<String> names = new HashSet<>();
          for (String place : rows.text(10).split(";")) if (place.startsWith("1#")) names.add(place.split("#", 3)[1]);
          for (String name : names) sheet.mentions.merge(language + "#" + name, 1, Integer::sum);
        }
      } catch (IOException | InterruptedException e) {
        throw new IllegalStateException(e);
      }
      return sheet;
    }).reduce(new Sheet(new HashMap<>(), new HashMap<>()), (a, b) -> {
      var sum = new Sheet(new HashMap<>(a.articles), new HashMap<>(a.mentions));
      b.articles.forEach((k, n) -> sum.articles.merge(k, n, Integer::sum));
      b.mentions.forEach((k, n) -> sum.mentions.merge(k, n, Integer::sum));
      return sum;
    });
    int all = sheets.articles.values().stream().mapToInt(Integer::intValue).sum();
    Map<String, Object> result = new java.util.TreeMap<>();
    for (String phantom : GkgReader.PHANTOMS) {
      String language = phantom.substring(0, 3);
      int articles = sheets.articles.getOrDefault(language, 0);
      int here = sheets.mentions.getOrDefault(phantom, 0);
      int everywhere = sheets.mentions.entrySet().stream().filter(e -> e.getKey().endsWith(phantom.substring(3))).mapToInt(Map.Entry::getValue).sum();
      result.put(phantom, ordered("articles", articles, "naming_it", here, "share", round((double) here / articles, 4),
          "share_in_other_languages", round((double) (everywhere - here) / (all - articles), 4)));
    }
    return result;
  }

  // --- Which country is an article about? ---------------------------------------------------------------------

  /**
   * English headlines that name exactly one country, against the country the body is judged to be about. The
   * headline is the start of GDELT's text, so mentions inside it are withheld from every method.
   */
  private Map<String, Object> focus() throws Exception {
    record Case(List<Article.Place> places, String expected, boolean test) {}
    List<Case> cases = new ArrayList<>();
    forEachArticle(slices().stream().filter(s -> !s.translated()).toList(), article -> {
      var named = Countries.namedIn(article.headline());
      if (named.size() != 1) return;
      var body = article.places().stream().filter(p -> p.offset() > article.headline().length() + 20).toList();
      if (body.stream().map(p -> Countries.byFips(p.fips())).distinct().count() < 2) return; // nothing to decide
      cases.add(new Case(body, named.getFirst().iso3(), !article.at().isBefore(SPLIT)));
    });
    Map<String, Focus> methods = new LinkedHashMap<>();
    methods.put("first mention", new Focus(1));
    methods.put("most mentions", new Focus(1e9));
    for (double halfLife : new double[] {200, 400, 800, 1600, 3200}) methods.put("half-life %.0f".formatted(halfLife), new Focus(halfLife));
    Map<String, Object> scores = new LinkedHashMap<>();
    methods.forEach((name, method) -> {
      double[] right = new double[2];
      double[] seen = new double[2];
      for (Case c : cases) {
        int week = c.test ? 1 : 0;
        seen[week]++;
        var shares = method.of(c.places);
        if (!shares.isEmpty() && shares.getFirst().iso3().equals(c.expected)) right[week]++;
      }
      scores.put(name, ordered("week1", round(right[0] / seen[0], 4), "week2", round(right[1] / seen[1], 4)));
    });
    return ordered("cases_week1", cases.stream().filter(c -> !c.test).count(), "cases_week2", cases.stream().filter(Case::test).count(), "accuracy", scores);
  }

  // --- Where is an outlet based? ------------------------------------------------------------------------------

  private Map<String, Object> homes() throws Exception {
    int known = 0, guessed = 0, right = 0;
    int unknown = 0, unknownGuessed = 0;
    for (var entry : Outlets.coverage(warehouse).entrySet()) {
      var truth = Countries.byDomain(entry.getKey());
      var guess = Outlets.guess(entry.getValue());
      if (truth.isPresent()) {
        known++;
        if (guess.isEmpty()) continue;
        guessed++;
        if (guess.get().equals(truth.get().iso3())) right++;
      } else {
        unknown++;
        if (guess.isPresent()) unknownGuessed++;
      }
    }
    return ordered("outlets_with_national_domain", known, "guessed", guessed, "guessed_correctly", right,
        "accuracy", round((double) right / guessed, 4), "other_outlets", unknown, "other_outlets_placed", unknownGuessed);
  }

  // --- Reprints -----------------------------------------------------------------------------------------------

  /**
   * Two outlets, one day, the same long headline and the same length: near-certain reprints, found without the
   * detector's help, since it never sees headlines. Beyond a day the test breaks down, because weather reports
   * and lottery draws repeat their headlines over new text.
   */
  private Map<String, Object> reprints() throws Exception {
    record Row(long group, String outlet, String headline, int words, boolean english) {}
    var rows = warehouse.query("SELECT coalesce(reprint_of, id), outlet, headline, words, language = 'eng', seen::DATE::VARCHAR FROM articles",
        r -> Map.entry(r.getString(6), new Row(r.getLong(1), r.getString(2), r.getString(3), r.getInt(4), r.getBoolean(5))));
    var random = new SplittableRandom(1);
    int[][] found = new int[2][2]; // by stream: {pairs, found}
    Map<String, List<Row>> byHeadline = new HashMap<>();
    Map<Long, List<Row>> byGroup = new HashMap<>();
    for (var entry : rows) {
      Row row = entry.getValue();
      if (Terms.words(row.headline).size() >= 6) byHeadline.computeIfAbsent(entry.getKey() + row.headline, k -> new ArrayList<>()).add(row);
      byGroup.computeIfAbsent(row.group, k -> new ArrayList<>()).add(row);
    }
    for (var group : byHeadline.values()) {
      Row a = group.get(random.nextInt(group.size())), b = group.get(random.nextInt(group.size()));
      if (a.outlet.equals(b.outlet) || Math.abs(a.words - b.words) > 0.05 * Math.max(a.words, b.words)) continue;
      int stream = a.english ? 0 : 1;
      found[stream][0]++;
      if (a.group == b.group) found[stream][1]++;
    }
    long pairs = 0, identical = 0, overlapping = 0;
    for (var group : byGroup.values()) {
      if (group.size() < 2) continue;
      Row a = group.get(0), b = group.get(1 + random.nextInt(group.size() - 1));
      pairs++;
      if (a.headline.equals(b.headline)) identical++;
      Set<String> shared = Terms.words(a.headline);
      int smaller = Math.min(shared.size(), Terms.words(b.headline).size());
      shared.retainAll(Terms.words(b.headline));
      if (shared.size() * 2 >= smaller && smaller > 0) overlapping++;
    }
    return ordered("articles", rows.size(), "distinct_texts", byGroup.size(), "reprint_share", round(1 - (double) byGroup.size() / rows.size(), 4),
        "certain_pairs_english", found[0][0], "found_english", round((double) found[0][1] / found[0][0], 4),
        "certain_pairs_translated", found[1][0], "found_translated", round((double) found[1][1] / found[1][0], 4),
        "detected_pairs", pairs, "with_identical_headline", round((double) identical / pairs, 4), "with_half_the_words_shared", round((double) overlapping / pairs, 4));
  }

  // --- Stories ------------------------------------------------------------------------------------------------

  private Map<String, Object> stories() throws Exception {
    Set<Kind> named = Set.of(Kind.COUNTRY, Kind.PLACE, Kind.PERSON, Kind.ORGANISATION);
    Set<Kind> mentions = Set.of(Kind.COUNTRY, Kind.PLACE, Kind.PERSON, Kind.ORGANISATION, Kind.THEME);
    Map<String, List<Stories.Settings>> methods = new LinkedHashMap<>();
    methods.put("headline words", settings(Set.of(Kind.WORD), 1, 0, 0.2, 0.3, 0.4));
    methods.put("names", settings(named, 0, 300, 0.25, 0.35, 0.45));
    methods.put("names and themes", settings(mentions, 0, 300, 0.25, 0.35, 0.45));
    for (double d : new double[] {0, 100, 300, 600}) methods.put("all, damping %.0f".formatted(d), settings(Set.of(Kind.values()), 0.5, d, 0.35, 0.45, 0.55));
    Map<Stories.Settings, Map<String, Object>> week1 = new HashMap<>();
    for (var own : methods.values()) week1.putAll(clusterings(days(5, 8), own)); // all at once would not fit in memory
    Map<String, Object> tuning = new LinkedHashMap<>();
    Map<String, Stories.Settings> chosen = new LinkedHashMap<>();
    methods.forEach((name, own) -> {
      own.forEach(s -> tuning.put("%s @ %.2f".formatted(name, s.threshold()), week1.get(s)));
      chosen.put(name, own.stream().max(java.util.Comparator.comparingDouble(s -> (double) week1.get(s).get("f1"))).orElseThrow());
    });
    var week2 = clusterings(days(12, 15), List.copyOf(chosen.values()));
    Map<String, Object> test = new LinkedHashMap<>();
    chosen.forEach((name, s) -> test.put("%s @ %.2f".formatted(name, s.threshold()), week2.get(s)));
    return ordered("week1_tuning", tuning, "week2_chosen", test);
  }

  private static List<Stories.Settings> settings(Set<Kind> kinds, double wordBonus, double damping, double... thresholds) {
    return Arrays.stream(thresholds).mapToObj(t -> new Stories.Settings(t, damping, wordBonus, 48, kinds)).toList();
  }

  /** Three days in the middle of each week are enough to rank the settings. */
  private List<Slice> days(int from, int to) throws Exception {
    var start = LocalDate.of(2025, 5, from).atStartOfDay();
    var end = LocalDate.of(2025, 5, to).atStartOfDay();
    return slices().stream().filter(s -> !s.at().isBefore(start) && s.at().isBefore(end)).toList();
  }

  /** Runs every setting over the same stream side by side, then scores each against the event coder. */
  private Map<Stories.Settings, Map<String, Object>> clusterings(List<Slice> slices, List<Stories.Settings> settings) throws Exception {
    record Candidate(Stories.Settings settings, Stories stories, Map<Long, Integer> assigned) {}
    List<Candidate> candidates = settings.stream().map(s -> new Candidate(s, new Stories(s), new HashMap<>())).toList();
    Map<Long, String> language = new HashMap<>();
    Reprints reprints = new Reprints(48);
    for (Slice slice : slices) {
      List<Article> originals = new ArrayList<>();
      forEachArticle(List.of(slice), article -> {
        long id = Hashing.of(article.url());
        if (language.putIfAbsent(id, article.language()) == null && reprints.original(article, id, hour(article)).isEmpty()) originals.add(article);
      });
      candidates.parallelStream().forEach(c -> {
        for (Article article : originals) c.assigned.put(Hashing.of(article.url()), c.stories.assign(article, hour(article)));
      });
    }
    Set<Long> clustered = candidates.getFirst().assigned.keySet();
    Coreference links = Coreference.load(feed, slices, clustered);
    Map<Stories.Settings, Map<String, Object>> scores = new LinkedHashMap<>();
    for (Candidate c : candidates) scores.put(c.settings, score(c.assigned, links, language));
    return scores;
  }

  /**
   * Averaged over articles: of the others in its story, how many report the same event (precision), and of the
   * others that report the same event, how many are in its story (recall). An article does not count as its own
   * partner, as it would in B-cubed, where leaving everything unclustered already scores a third.
   */
  static Map<String, Object> score(Map<Long, Integer> assigned, Coreference links, Map<Long, String> language) {
    Map<Integer, Integer> storySize = new HashMap<>();
    for (long article : links.linked()) storySize.merge(assigned.get(article), 1, Integer::sum);
    double precision = 0, recall = 0, foreignRecall = 0;
    int grouped = 0, foreign = 0;
    for (long article : links.linked()) {
      Set<Long> partners = links.partners(article);
      int story = assigned.get(article);
      int hits = 0, abroad = 0, abroadHits = 0;
      for (long partner : partners) {
        boolean hit = assigned.get(partner) == story;
        if (hit) hits++;
        if (!language.get(partner).equals(language.get(article))) {
          abroad++;
          if (hit) abroadHits++;
        }
      }
      if (storySize.get(story) > 1) {
        grouped++;
        precision += hits / (storySize.get(story) - 1.0);
      }
      recall += (double) hits / partners.size();
      if (abroad > 0) {
        foreign++;
        foreignRecall += (double) abroadHits / abroad;
      }
    }
    int n = links.linked().size();
    precision /= Math.max(1, grouped);
    recall /= n;
    return ordered("linked_articles", n, "precision", round(precision, 4), "recall", round(recall, 4), "f1", round(2 * precision * recall / (precision + recall), 4),
        "cross_language_recall", round(foreignRecall / Math.max(1, foreign), 4), "cross_language_articles", foreign);
  }

  // --- Tone --------------------------------------------------------------------------------------------------

  private static final String NEWSMTSC =
      "https://raw.githubusercontent.com/fhamborg/NewsMTSC/6b838e00f54423c253806327a0ae24dbffa24c9e/NewsSentiment/experiments/default/datasets/newsmtsc-rw-hf/test.jsonl";
  private static final String SENTINEWS = "https://www.clarin.si/repository/xmlui/bitstream/handle/11356/1110/SentiNews_sentence-level.txt";

  /** The model against people: news sentences labelled by hand, in English and Slovenian. */
  private Map<String, Object> tone() throws Exception {
    var json = new ObjectMapper();
    Map<String, Set<Integer>> english = new LinkedHashMap<>();
    for (String line : Files.readAllLines(labelled("newsmtsc.jsonl", NEWSMTSC))) {
      var node = json.readTree(line);
      english.computeIfAbsent(node.get("sentence").asText(), k -> new HashSet<>()).add((int) Double.parseDouble(node.get("polarity").asText()));
    }
    english.values().removeIf(labels -> labels.size() > 1); // praised and criticised at once
    Map<String, Set<Integer>> slovenian = new LinkedHashMap<>();
    List<String> lines = new ArrayList<>(Files.readAllLines(labelled("sentinews.tsv", SENTINEWS)));
    lines.removeFirst();
    java.util.Collections.shuffle(lines, new java.util.Random(1));
    for (String line : lines.subList(0, 3000)) {
      String[] f = line.split("\t", -1);
      slovenian.put(f[3], Set.of(Map.of("negative", -1, "neutral", 0, "positive", 1).get(f[f.length - 1].strip())));
    }
    try (var model = new ToneModel(data.resolve("model"))) {
      return ordered("english_news", againstPeople(model, english), "slovenian_news", againstPeople(model, slovenian));
    }
  }

  private static Map<String, Object> againstPeople(ToneModel model, Map<String, Set<Integer>> labelled) throws Exception {
    List<String> texts = List.copyOf(labelled.keySet());
    int[] truth = texts.stream().mapToInt(t -> labelled.get(t).iterator().next()).toArray();
    long start = System.nanoTime();
    ToneModel.Tone[] tones = model.score(texts);
    double seconds = (System.nanoTime() - start) / 1e9;
    int[][] confusion = new int[3][3];
    for (int i = 0; i < truth.length; i++) {
      var t = tones[i];
      int guess = t.negative() > Math.max(t.neutral(), t.positive()) ? 0 : t.positive() > t.neutral() ? 2 : 1;
      confusion[truth[i] + 1][guess]++;
    }
    double f1 = 0;
    int right = 0, commonest = 0;
    for (int c = 0; c < 3; c++) {
      int k = c;
      int actual = Arrays.stream(confusion[c]).sum();
      int guessed = Arrays.stream(confusion).mapToInt(row -> row[k]).sum();
      f1 += 2.0 * confusion[c][c] / (actual + guessed) / 3;
      right += confusion[c][c];
      commonest = Math.max(commonest, actual);
    }
    double wins = 0, pairs = 0;
    for (int i = 0; i < truth.length; i++) {
      if (truth[i] != 1) continue;
      for (int j = 0; j < truth.length; j++) {
        if (truth[j] != -1) continue;
        pairs++;
        wins += tones[i].score() > tones[j].score() ? 1 : tones[i].score() == tones[j].score() ? 0.5 : 0;
      }
    }
    return ordered("sentences", truth.length, "auc_positive_vs_negative", round(wins / pairs, 4), "macro_f1", round(f1, 4),
        "accuracy", round((double) right / truth.length, 4), "commonest_class", round((double) commonest / truth.length, 4), "sentences_per_s", round(truth.length / seconds, 0));
  }

  private Path labelled(String name, String source) throws IOException {
    Path file = Files.createDirectories(data.resolve("labelled")).resolve(name);
    if (!Files.exists(file)) try (var in = URI.create(source).toURL().openStream()) {
      Files.copy(in, file);
    }
    return file;
  }

  // --- Adjustment -------------------------------------------------------------------------------------------

  /**
   * Two tests of the adjustment. Prediction: on held-out articles, does knowing outlet and country effects
   * help? Agreement: split the world's outlets into two random halves and score every country from each; a
   * measure of the country rather than of its reporters should come out the same twice.
   */
  private Map<String, Object> adjustment() throws Exception {
    Map<String, Object> result = new LinkedHashMap<>();
    for (String measure : List.of("model", "gdelt")) {
      var corpus = Corpus.load(warehouse, measure);
      var data = corpus.data();
      var random = new SplittableRandom(1);
      float[] train = new float[data.size()];
      for (int i = 0; i < train.length; i++) train[i] = random.nextInt(5) == 0 ? 0 : 1;
      Map<String, Object> grid = new LinkedHashMap<>();
      double[] plain = AdjustedTone.plainMeans(data, train);
      double mean = weightedMean(data.tone(), train);
      grid.put("country means only", round(explained(data, train, mean, i -> {
        double sum = 0, share = 0;
        for (int k = data.start()[i]; k < data.start()[i + 1]; k++) {
          if (Double.isNaN(plain[data.country()[k]])) continue;
          sum += data.share()[k] * plain[data.country()[k]];
          share += data.share()[k];
        }
        return share == 0 ? mean : sum / share;
      }), 4));
      for (double outlet : new double[] {1, 3, 10, 30}) for (double country : new double[] {3, 30}) {
        var fit = new AdjustedTone(outlet, country).fit(data, train);
        grid.put("outlet ridge %.0f, country ridge %.0f".formatted(outlet, country), round(explained(data, train, mean, i -> fit.predict(data, i)), 4));
      }
      result.put(measure, ordered("articles", data.size(), "outlets", data.outlets(), "held_out_r2", grid, "split_half", splitHalf(data)));
    }
    return result;
  }

  private static double explained(AdjustedTone.Data data, float[] train, double mean, java.util.function.IntToDoubleFunction predict) {
    double error = 0, total = 0;
    for (int i = 0; i < data.size(); i++) {
      if (train[i] != 0) continue;
      error += Math.pow(data.tone()[i] - predict.applyAsDouble(i), 2);
      total += Math.pow(data.tone()[i] - mean, 2);
    }
    return 1 - error / total;
  }

  private static double weightedMean(float[] values, float[] weight) {
    double sum = 0, total = 0;
    for (int i = 0; i < values.length; i++) {
      sum += weight[i] * values[i];
      total += weight[i];
    }
    return sum / total;
  }

  private static Map<String, Object> splitHalf(AdjustedTone.Data data) {
    int repeats = 20;
    var scores = IntStream.range(0, repeats).parallel().mapToObj(repeat -> {
      var random = new SplittableRandom(100 + repeat);
      boolean[] first = new boolean[data.outlets()];
      for (int i = 0; i < first.length; i++) first[i] = random.nextBoolean();
      double[][] plain = new double[2][], adjusted = new double[2][], steadied = new double[2][], amount = new double[2][data.countries()];
      for (int half = 0; half < 2; half++) {
        float[] weight = new float[data.size()];
        for (int i = 0; i < weight.length; i++) {
          if (first[data.outlet()[i]] != (half == 0)) continue;
          weight[i] = 1;
          for (int k = data.start()[i]; k < data.start()[i + 1]; k++) amount[half][data.country()[k]] += data.share()[k];
        }
        plain[half] = AdjustedTone.plainMeans(data, weight);
        adjusted[half] = Corpus.ESTIMATOR.fit(data, weight).country();
        steadied[half] = new AdjustedTone(1e9, Corpus.COUNTRY_RIDGE).fit(data, weight).country(); // no outlet effects
      }
      int[] usable = IntStream.range(0, data.countries()).filter(c -> amount[0][c] >= 50 && amount[1][c] >= 50).toArray();
      return new double[] {correlation(plain, usable), correlation(adjusted, usable), usable.length, correlation(steadied, usable)};
    }).toList();
    double[] plain = scores.stream().mapToDouble(s -> s[0]).toArray();
    double[] adjusted = scores.stream().mapToDouble(s -> s[1]).toArray();
    double[] steadied = scores.stream().mapToDouble(s -> s[3]).toArray();
    return ordered("repeats", repeats, "countries", round(scores.stream().mapToDouble(s -> s[2]).average().orElseThrow(), 0),
        "plain_mean_agreement", round(Arrays.stream(plain).average().orElseThrow(), 4), "country_effects_only_agreement", round(Arrays.stream(steadied).average().orElseThrow(), 4), "adjusted_agreement", round(Arrays.stream(adjusted).average().orElseThrow(), 4),
        "repeats_where_adjusted_beats_both", IntStream.range(0, repeats).filter(i -> adjusted[i] > Math.max(plain[i], steadied[i])).count());
  }

  private static double correlation(double[][] halves, int[] columns) {
    double[] a = Arrays.stream(columns).mapToDouble(c -> halves[0][c]).toArray();
    double[] b = Arrays.stream(columns).mapToDouble(c -> halves[1][c]).toArray();
    double ma = Arrays.stream(a).average().orElse(0), mb = Arrays.stream(b).average().orElse(0);
    double ab = 0, aa = 0, bb = 0;
    for (int i = 0; i < a.length; i++) {
      ab += (a[i] - ma) * (b[i] - mb);
      aa += (a[i] - ma) * (a[i] - ma);
      bb += (b[i] - mb) * (b[i] - mb);
    }
    return ab / Math.sqrt(aa * bb);
  }

  // --- Shared -----------------------------------------------------------------------------------------------

  private void forEachArticle(List<Slice> slices, java.util.function.Consumer<Article> visit) throws IOException, InterruptedException {
    for (Slice slice : slices) {
      try (var in = Feed.open(feed.fetch(slice, Slice.Table.GKG).orElseThrow())) {
        GkgReader.read(in, visit);
      }
    }
  }

  private static long hour(Article article) {
    return article.at().toEpochSecond(ZoneOffset.UTC) / 3600;
  }

  private static double median(double[] values) {
    double[] sorted = values.clone();
    Arrays.sort(sorted);
    return sorted[sorted.length / 2];
  }

  private static double round(double value, int places) {
    double scale = Math.pow(10, places);
    return Math.round(value * scale) / scale;
  }

  private static Map<String, Object> ordered(Object... pairs) {
    Map<String, Object> map = new LinkedHashMap<>();
    for (int i = 0; i < pairs.length; i += 2) map.put((String) pairs[i], pairs[i + 1]);
    return map;
  }
}
