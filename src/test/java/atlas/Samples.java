package atlas;

import atlas.feed.Article;
import atlas.feed.Article.Place;
import atlas.feed.Article.Theme;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Articles and GDELT files made up for tests. */
public final class Samples {
  public static final LocalDateTime NOON = LocalDateTime.parse("2025-05-08T12:00:00");

  private Samples() {}

  public static Article article(String url, LocalDateTime at, String headline, List<Place> places, List<Theme> themes, List<String> people) {
    return new Article(url, "example.com", "eng", at, headline, 300, -1f, places, themes, people, List.of());
  }

  /** A run of themes at irregular offsets, as a real article would have. The seed stands for the text. */
  public static List<Theme> prose(int seed, int length, int shift) {
    var random = new SplittableRandom(seed);
    List<Theme> themes = new ArrayList<>();
    for (int i = 0, offset = shift; i < length; i++) themes.add(new Theme(random.nextInt(40), offset += 5 + random.nextInt(90)));
    return themes;
  }

  /** A GKG row for the given story: articles on one story share a place and its cast. */
  public static String row(int article, int story, String stamp, String outlet, String language) {
    String[] f = new String[27];
    java.util.Arrays.fill(f, "");
    f[0] = stamp + "-" + article;
    f[1] = stamp;
    f[2] = "1";
    f[3] = outlet;
    f[4] = "https://" + outlet + "/" + stamp + "/" + article;
    StringBuilder themes = new StringBuilder();
    for (Theme theme : prose(article + 1000, 30, 0)) themes.append("T").append(theme.code()).append(',').append(theme.offset()).append(';');
    f[8] = themes.toString();
    String country = story % 2 == 0 ? "IN" : "FR";
    f[10] = "4#Town %d#%s#%s01#1#20.5#77.5#%d#40;1#Country#%s#%s##20#77#%s#90".formatted(story, country, country, 9000 + story, country, country, country);
    StringBuilder people = new StringBuilder("Person %d,55;Deputy %d,120".formatted(story, story));
    StringBuilder bodies = new StringBuilder("Ministry %d,75".formatted(story));
    for (int i = 0; i < 12; i++) { // a real article brings a couple of dozen names
      people.append(";Witness %d %d,%d".formatted(story, i, 200 + 40 * i));
      bodies.append(";Agency %d %d,%d".formatted(story, i, 220 + 40 * i));
    }
    f[12] = people.toString();
    f[14] = bodies.toString();
    f[15] = "-2.5,1,3.5,4.5,20,0,312";
    f[17] = "wc:312,c1.1:4";
    f[25] = language.equals("eng") ? "" : "srclc:" + language + ";eng:GT 1.0";
    f[26] = "<PAGE_TITLE>Story %d reported by %s &amp; others</PAGE_TITLE>".formatted(story, outlet);
    return String.join("\t", f);
  }

  public static void zip(Path file, List<String> rows) throws IOException {
    var bytes = new ByteArrayOutputStream();
    try (var zip = new ZipOutputStream(bytes)) {
      zip.putNextEntry(new ZipEntry(file.getFileName().toString().replace(".zip", "")));
      zip.write((String.join("\n", rows) + "\n").getBytes(StandardCharsets.UTF_8));
    }
    Files.write(file, bytes.toByteArray());
  }
}
