package atlas.story;

import atlas.feed.Article;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * An article as a bag of language-independent terms. GDELT translates 65 languages before it extracts people,
 * places, organisations and themes, so those already live in one shared vocabulary: a Turkish and a Spanish
 * report of the same event overlap here even though their headlines share no word.
 */
public final class Terms {
  /** Kinds of term, with how much each says about which story this is. The kind sits in a term's low bits. */
  public enum Kind {
    COUNTRY(0.5f),
    PLACE(1f),
    PERSON(1.5f),
    ORGANISATION(1f),
    THEME(0.35f),
    WORD(1f);

    static final int MASK = 7;
    final float weight;

    Kind(float weight) {
      this.weight = weight;
    }

    long term(long hash) {
      return (hash & ~(long) MASK) | (ordinal() + 1); // never zero
    }

    static Kind of(long term) {
      return VALUES[(int) (term & MASK) - 1];
    }

    private static final Kind[] VALUES = values();
  }

  private static final Pattern NOT_WORD = Pattern.compile("[^\\p{L}\\p{N}]+");

  private Terms() {}

  /** Terms with their counts. */
  static LongMap of(Article article, Set<Kind> kinds) {
    LongMap terms = new LongMap(64);
    for (var place : article.places()) {
      Kind kind = place.precise() ? Kind.PLACE : Kind.COUNTRY;
      if (kinds.contains(kind)) terms.add(kind.term(Hashing.of(place.feature())), 1);
      if (place.precise() && kinds.contains(Kind.COUNTRY)) terms.add(Kind.COUNTRY.term(Hashing.of(place.fips())), 1);
    }
    if (kinds.contains(Kind.PERSON)) for (String name : article.people()) terms.add(Kind.PERSON.term(Hashing.of(name)), 1);
    if (kinds.contains(Kind.ORGANISATION)) {
      for (String name : article.organisations()) terms.add(Kind.ORGANISATION.term(Hashing.of(name)), 1);
    }
    if (kinds.contains(Kind.THEME)) for (var theme : article.themes()) terms.add(Kind.THEME.term(theme.code()), 1);
    if (kinds.contains(Kind.WORD)) for (String word : words(article.headline())) terms.add(Kind.WORD.term(Hashing.of(word)), 1);
    return terms;
  }

  /** Lower-cased headline words; scripts written without spaces are cut into character pairs. */
  public static Set<String> words(String headline) {
    Set<String> words = new HashSet<>();
    for (String token : NOT_WORD.split(headline.toLowerCase(Locale.ROOT))) {
      if (token.length() > 2 && unspaced(token.charAt(0))) {
        for (int i = 0; i + 2 <= token.length(); i++) words.add(token.substring(i, i + 2));
      } else if (token.length() > 2) {
        words.add(token);
      }
    }
    return words;
  }

  private static boolean unspaced(char c) {
    return switch (Character.UnicodeScript.of(c)) {
      case HAN, HIRAGANA, KATAKANA, THAI, LAO, KHMER, MYANMAR -> true;
      default -> false;
    };
  }
}
