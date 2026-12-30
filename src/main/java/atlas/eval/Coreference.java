package atlas.eval;

import atlas.feed.Feed;
import atlas.feed.Rows;
import atlas.feed.Slice;
import atlas.story.Hashing;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Which articles report the same event, according to GDELT's separate event coder. Its mentions table links
 * each coded event (who did what to whom, where) to every article that reports it, in any language. The coder
 * reads grammar and never sees our clusters, which makes it an outside opinion, though not a perfect one: it
 * misses many true pairs and merges some distinct events. It ranks methods; it does not certify them.
 */
final class Coreference {
  private static final int EVENT = 0, EVENT_TIME = 1, MENTION_TIME = 2, TYPE = 3, URL = 5, CONFIDENCE = 11;
  private static final int CROWDED = 40; // "the president spoke" is coded alike everywhere

  private final Map<Long, List<Long>> eventsOf = new HashMap<>();
  private final Map<Long, List<Long>> articlesOf = new HashMap<>();

  static Coreference load(Feed feed, List<Slice> slices, Set<Long> articles) throws IOException, InterruptedException {
    Coreference links = new Coreference();
    for (Slice slice : slices) {
      var file = feed.fetch(slice, Slice.Table.MENTIONS);
      if (file.isEmpty()) continue;
      try (var in = Feed.open(file.get())) {
        for (Rows rows = new Rows(in); rows.advance(); ) {
          if (rows.columns() <= CONFIDENCE || !rows.text(TYPE).equals("1")) continue;
          if (Integer.parseInt(rows.text(CONFIDENCE)) < 50) continue;
          if (!rows.text(EVENT_TIME).regionMatches(0, rows.text(MENTION_TIME), 0, 6)) continue; // an anniversary
          long article = Hashing.of(rows.text(URL));
          if (!articles.contains(article)) continue;
          long event = Long.parseLong(rows.text(EVENT));
          links.articlesOf.computeIfAbsent(event, k -> new ArrayList<>()).add(article);
        }
      }
    }
    links.articlesOf.values().removeIf(group -> new HashSet<>(group).size() < 2 || group.size() > CROWDED);
    links.articlesOf.forEach((event, group) -> {
      for (long article : new HashSet<>(group)) links.eventsOf.computeIfAbsent(article, k -> new ArrayList<>()).add(event);
    });
    return links;
  }

  /** Articles with at least one partner. */
  Set<Long> linked() {
    return eventsOf.keySet();
  }

  /** The articles that share an event with this one. */
  Set<Long> partners(long article) {
    Set<Long> partners = new HashSet<>();
    for (long event : eventsOf.getOrDefault(article, List.of())) partners.addAll(articlesOf.get(event));
    partners.remove(article);
    return partners;
  }
}
