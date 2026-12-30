package atlas.feed;

import atlas.feed.Article.Place;
import atlas.feed.Article.Theme;
import atlas.story.Hashing;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;

/** Reads GKG 2.1 rows into {@link Article}s. */
public final class GkgReader {
  private static final int DATE = 1, SOURCE_TYPE = 2, OUTLET = 3, URL = 4, THEMES = 8, PLACES = 10, PEOPLE = 12;
  private static final int ORGANISATIONS = 14, TONE = 15, TRANSLATION = 25, EXTRAS = 26, WIDTH = 27;

  /**
   * Countries that GDELT's machine translation puts into articles that never mention them, as language and name.
   * Spanish "ante" (before) comes out as "suede", which the geocoder takes for the French name of Sweden; the
   * others look like the same kind of accident. {@code atlas evaluate phantoms} measures them. Only bare country
   * names are dropped: an article that names Bangkok is still about Thailand.
   */
  public static final Set<String> PHANTOMS = Set.of("spa#Suede", "jpn#Thailand", "bos#Ireland", "tha#Ireland", "tha#South Africa", "urd#Mali");

  /** What a file yielded. Rows that cannot be used are counted, never silently lost. */
  public record Tally(int read, int rejected) {
    public Tally plus(Tally other) {
      return new Tally(read + other.read, rejected + other.rejected);
    }
  }

  private GkgReader() {}

  public static Tally read(InputStream in, Consumer<Article> sink) throws IOException {
    Rows rows = new Rows(in);
    int read = 0;
    int rejected = 0;
    while (rows.advance()) {
      read++;
      Article article = article(rows);
      if (article == null) rejected++;
      else sink.accept(article);
    }
    return new Tally(read, rejected);
  }

  private static Article article(Rows rows) {
    if (rows.columns() != WIDTH || !rows.text(SOURCE_TYPE).equals("1")) return null; // 1 = the open web
    String url = rows.text(URL);
    String headline = Entities.decode(between(rows.text(EXTRAS), "<PAGE_TITLE>", "</PAGE_TITLE>")).strip();
    if (headline.isEmpty() || !(url.startsWith("https://") || url.startsWith("http://"))) return null;
    String language = language(rows.text(TRANSLATION));
    try {
      String[] tone = rows.text(TONE).split(",");
      return new Article(
          url,
          rows.text(OUTLET).toLowerCase(Locale.ROOT),
          language,
          Slice.parseStamp(rows.text(DATE)),
          headline,
          tone.length > 6 ? Integer.parseInt(tone[6]) : 0,
          Float.parseFloat(tone[0]),
          places(rows.text(PLACES), language),
          themes(rows.text(THEMES)),
          names(rows.text(PEOPLE)),
          names(rows.text(ORGANISATIONS)));
    } catch (RuntimeException malformed) {
      return null;
    }
  }

  /** {@code srclc:spa;eng:Moses...} for machine-translated articles, empty for English ones. */
  private static String language(String translation) {
    return translation.startsWith("srclc:") ? translation.substring(6, 9) : "eng";
  }

  private static List<Place> places(String column, String language) {
    List<Place> places = new ArrayList<>();
    forEach(column, ';', item -> {
      String[] f = item.split("#", -1);
      if (f.length < 9 || f[2].isEmpty() || f[5].isEmpty() || f[6].isEmpty()) return;
      boolean precise = !f[0].equals("1");
      if (!precise && PHANTOMS.contains(language + "#" + f[1])) return;
      // Country and US state mentions carry a code, not a gazetteer id, in the feature column.
      places.add(new Place(f[2], precise ? f[7] : f[2], precise, Float.parseFloat(f[5]), Float.parseFloat(f[6]),
          Integer.parseInt(f[8])));
    });
    return places;
  }

  private static List<Theme> themes(String column) {
    List<Theme> themes = new ArrayList<>();
    forEach(column, ';', item -> {
      int comma = item.lastIndexOf(',');
      if (comma > 0) themes.add(new Theme(Hashing.of(item, 0, comma), Integer.parseInt(item, comma + 1, item.length(), 10)));
    });
    return themes;
  }

  private static List<String> names(String column) {
    var names = new LinkedHashSet<String>();
    forEach(column, ';', item -> {
      int comma = item.lastIndexOf(',');
      if (comma > 0) names.add(item.substring(0, comma).toLowerCase(Locale.ROOT));
    });
    return List.copyOf(names);
  }

  private static void forEach(String column, char separator, Consumer<String> visit) {
    for (int from = 0; from < column.length(); ) {
      int to = column.indexOf(separator, from);
      if (to < 0) to = column.length();
      if (to > from) visit.accept(column.substring(from, to));
      from = to + 1;
    }
  }

  private static String between(String text, String open, String close) {
    int from = text.indexOf(open);
    if (from < 0) return "";
    int to = text.indexOf(close, from += open.length());
    return to < 0 ? "" : text.substring(from, to);
  }
}
