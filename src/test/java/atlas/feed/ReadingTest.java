package atlas.feed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import atlas.Samples;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

class ReadingTest {
  /** Hands out a few bytes at a time, so rows straddle every possible buffer edge. */
  private static InputStream trickle(byte[] bytes, long seed) {
    var random = new SplittableRandom(seed);
    return new ByteArrayInputStream(bytes) {
      @Override
      public synchronized int read(byte[] into, int from, int length) {
        return super.read(into, from, Math.min(length, 1 + random.nextInt(7)));
      }
    };
  }

  @Test
  void rowsAgreeWithSplittingStrings() throws IOException {
    var random = new SplittableRandom(3);
    List<String> lines = new ArrayList<>();
    for (int i = 0; i < 400; i++) {
      StringBuilder line = new StringBuilder();
      for (int c = 0, n = 1 + random.nextInt(60); c < n; c++) line.append(c == 0 ? "" : "\t").append(random.nextInt(3) == 0 ? "" : "héllo 世界 " + random.nextInt());
      lines.add(line.toString());
    }
    for (String ending : List.of("\n", "")) {
      var rows = new Rows(trickle((String.join("\n", lines) + ending).getBytes(StandardCharsets.UTF_8), 5));
      for (String line : lines) {
        assertTrue(rows.advance());
        String[] expected = line.split("\t", -1);
        assertEquals(expected.length, rows.columns());
        for (int c = 0; c < expected.length; c++) assertEquals(expected[c], rows.text(c));
      }
      assertEquals(false, rows.advance());
    }
  }

  @Test
  void rowsLongerThanTheBufferGrowIt() throws IOException {
    String wide = "x".repeat(3_000_000);
    var rows = new Rows(new ByteArrayInputStream(("a\t" + wide + "\nb\tc\n").getBytes(StandardCharsets.UTF_8)));
    assertTrue(rows.advance());
    assertEquals(wide, rows.text(1));
    assertTrue(rows.advance());
    assertEquals("c", rows.text(1));
  }

  @Test
  void readsAnArticleAndCountsWhatItRejects() throws IOException {
    String good = Samples.row(1, 4, "20250508120000", "lemonde.fr", "fra");
    String untitled = good.replaceAll("<PAGE_TITLE>.*</PAGE_TITLE>", "");
    String script = good.replace("https://lemonde.fr", "javascript:alert(1)//");
    List<Article> articles = new ArrayList<>();
    var tally = GkgReader.read(new ByteArrayInputStream(String.join("\n", good, untitled, script, "broken\trow").getBytes(StandardCharsets.UTF_8)), articles::add);
    assertEquals(new GkgReader.Tally(4, 3), tally);
    Article article = articles.getFirst();
    assertEquals("Story 4 reported by lemonde.fr & others", article.headline());
    assertEquals("fra", article.language());
    assertEquals(312, article.words());
    assertEquals(List.of("person 4", "deputy 4"), article.people().subList(0, 2));
    assertEquals(new Article.Place("IN", "9004", true, 20.5f, 77.5f, 40), article.places().get(0));
    assertEquals(false, article.places().get(1).precise());
    assertEquals(30, article.themes().size());
  }

  @Test
  void dropsCountriesThatOnlyTheTranslationMentions() throws IOException {
    String row = Samples.row(1, 4, "20250508120000", "elpais.com", "spa").replace("1#Country#", "1#Suede#SW#SW##62#15#SW#70;1#Country#");
    List<Article> articles = new ArrayList<>();
    GkgReader.read(new ByteArrayInputStream((row + "\n" + row.replace("srclc:spa", "srclc:fra")).getBytes(StandardCharsets.UTF_8)), articles::add);
    assertEquals(List.of("IN", "IN"), articles.get(0).places().stream().map(Article.Place::fips).toList());
    assertEquals(List.of("IN", "SW", "IN"), articles.get(1).places().stream().map(Article.Place::fips).toList());
  }

  @Test
  void decodesHeadlines() {
    assertEquals("Beşiktaş & co", Entities.decode("Be&#x15F;ikta&#351; &amp; co"));
    assertEquals("it’s", Entities.decode("it&amp;#8217;s"));
    assertEquals("AT&T; &bogus; &#xZZ; &", Entities.decode("AT&T; &bogus; &#xZZ; &"));
    assertEquals("𝄞", Entities.decode("&#x1D11E;"));
  }

  @Test
  void enumeratesBothStreams() {
    var slices = Slice.range(Samples.NOON, Samples.NOON.plusHours(1), Duration.ofMinutes(15));
    assertEquals(8, slices.size());
    assertEquals("20250508121500.translation.gkg.csv.zip", slices.get(3).fileName(Slice.Table.GKG));
    assertThrows(IllegalArgumentException.class, () -> Slice.range(Samples.NOON, Samples.NOON, Duration.ofMinutes(10)));
  }
}
