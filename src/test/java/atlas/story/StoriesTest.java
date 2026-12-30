package atlas.story;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import atlas.Samples;
import atlas.feed.Article;
import atlas.feed.Article.Place;
import atlas.feed.Article.Theme;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.OptionalLong;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

class StoriesTest {
  private static Article report(int story, int n, String headline) {
    var random = new SplittableRandom(story * 1000L + n);
    List<Place> places = List.of(new Place("IN", String.valueOf(story), true, 0, 0, 10));
    List<Theme> themes = Samples.prose(random.nextInt(), 20, 0);
    return Samples.article("https://a.com/" + story + "/" + n, Samples.NOON, headline, places, themes, List.of("leader " + story, "rival " + story));
  }

  @Test
  void reportsInDifferentLanguagesMeetInOneStory() {
    var stories = new Stories(Stories.Settings.DEFAULT);
    for (int i = 10; i < 200; i++) stories.assign(report(i, 0, "filler " + i), 0); // so that terms have frequencies
    int first = stories.assign(report(1, 1, "Ceasefire agreed after four days"), 1);
    assertEquals(first, stories.assign(report(1, 2, "Dört günün ardından ateşkes"), 2));
    assertEquals(first, stories.assign(report(1, 3, "四日后达成停火"), 3));
    assertNotEquals(first, stories.assign(report(2, 1, "Ceasefire talks elsewhere"), 3));
  }

  @Test
  void aSharedCountryIsNotAStory() {
    var stories = new Stories(Stories.Settings.DEFAULT);
    for (int i = 0; i < 100; i++) stories.assign(report(i, 0, "filler " + i), 0);
    var britain = List.of(new Place("UK", "UK", false, 0, 0, 5));
    int horoscope = stories.assign(Samples.article("https://a.com/1", Samples.NOON, "Your horoscope today", britain, List.of(), List.of()), 1);
    int football = stories.assign(Samples.article("https://a.com/2", Samples.NOON, "Leeds win promotion", britain, List.of(), List.of()), 1);
    assertNotEquals(horoscope, football, "their mentions agree perfectly, but there is only one of them");
  }

  @Test
  void storiesCloseWhenTheyGoQuiet() {
    var stories = new Stories(Stories.Settings.DEFAULT);
    int first = stories.assign(report(1, 1, "a"), 0);
    assertNotEquals(first, stories.assign(report(1, 2, "a"), 49));
    assertEquals(1, stories.openStories());
  }

  @Test
  void aCheckpointChangesNothing() throws IOException {
    var random = new SplittableRandom(9);
    List<Article> stream = new ArrayList<>();
    for (int i = 0; i < 3000; i++) stream.add(report(random.nextInt(300), i, "headline " + random.nextInt(50)));
    var straight = new Stories(Stories.Settings.DEFAULT);
    var resumed = new Stories(Stories.Settings.DEFAULT);
    for (int i = 0; i < stream.size(); i++) {
      if (i % 700 == 699) {
        var bytes = new ByteArrayOutputStream();
        resumed.write(new DataOutputStream(bytes));
        resumed = new Stories(Stories.Settings.DEFAULT);
        resumed.read(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())));
      }
      assertEquals(straight.assign(stream.get(i), i / 25), resumed.assign(stream.get(i), i / 25), "article " + i);
    }
  }

  @Test
  void reprintsAreFoundUnderNewHeadlinesAndFurniture() {
    var reprints = new Reprints(48);
    var original = Samples.article("https://a.com/1", Samples.NOON, "One headline", List.of(), Samples.prose(1, 60, 0), List.of());
    assertEquals(OptionalLong.empty(), reprints.original(original, 1, 0));
    List<Theme> framed = new ArrayList<>(Samples.prose(77, 4, 0)); // a menu above the story
    framed.addAll(Samples.prose(1, 60, 400));
    var copy = Samples.article("https://b.com/1", Samples.NOON, "Another entirely", List.of(), framed, List.of());
    assertEquals(OptionalLong.of(1), reprints.original(copy, 2, 5));
    assertEquals(OptionalLong.of(1), reprints.original(copy, 3, 60), "still remembered a generation later");
    var other = Samples.article("https://c.com/1", Samples.NOON, "One headline", List.of(), Samples.prose(2, 60, 0), List.of());
    assertEquals(OptionalLong.empty(), reprints.original(other, 4, 60), "the headline alone means nothing");
    assertEquals(OptionalLong.empty(), reprints.original(copy, 5, 500), "forgotten in the end");
  }

  @Test
  void signaturesEstimateOverlap() {
    var a = Samples.prose(1, 400, 0);
    var b = new ArrayList<>(a.subList(0, 200));
    b.addAll(Samples.prose(2, 200, a.get(199).offset()));
    double exact = 199.0 / (399 + 200);
    assertEquals(exact, Reprints.similarity(Reprints.signature(a), Reprints.signature(b)), 0.2);
  }

  @Test
  void longMapMatchesHashMap() {
    var random = new SplittableRandom(4);
    var ours = new LongMap(4);
    var theirs = new HashMap<Long, Float>();
    for (int i = 0; i < 20_000; i++) {
      long key = 1 + random.nextInt(5000) * 4096L; // clashes in the low bits
      assertEquals(theirs.merge(key, 1f, Float::sum), ours.add(key, 1));
    }
    assertEquals(theirs.size(), ours.size());
    theirs.forEach((key, value) -> assertEquals(value, ours.get(key)));
    assertEquals(0, ours.get(3));
    assertTrue(ours.cutoff(10) >= ours.cutoff(100));
  }
}
