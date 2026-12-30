package atlas.geo;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** The join between GDELT's FIPS 10-4 country codes and the ISO codes that maps and domains use. */
public final class Countries {
  public record Country(String iso2, String iso3, int numeric, double lat, double lon, String name) {}

  /** Country-code domains sold to anyone, which say nothing about where an outlet is. */
  private static final Set<String> GENERIC =
      Set.of("tv", "co", "io", "me", "ai", "fm", "cc", "ly", "la", "ws", "to", "gg", "im", "am", "is", "st", "tk", "ml",
          "ga", "cf", "gq", "nu", "pw", "sh", "vc", "ag", "su", "eu", "asia");

  private static final Map<String, Country> BY_FIPS = new HashMap<>();
  private static final Map<String, Country> BY_ISO3 = new LinkedHashMap<>();
  private static final Map<String, Country> BY_DOMAIN = new HashMap<>();

  static {
    var in = Countries.class.getResourceAsStream("/geo/countries.tsv");
    try (var reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
      for (String line; (line = reader.readLine()) != null; ) {
        if (line.startsWith("#")) continue;
        String[] f = line.split("\t");
        // Two FIPS codes can share one country: Gaza and the West Bank, or Serbia before and after 2006.
        Country country = BY_ISO3.computeIfAbsent(f[2], iso3 -> new Country(
            f[1], iso3, Integer.parseInt(f[3]), Double.parseDouble(f[4]), Double.parseDouble(f[5]), f[6]));
        BY_FIPS.put(f[0], country);
        String domain = f[1].equals("GB") ? "uk" : f[1].toLowerCase(Locale.ROOT);
        if (!GENERIC.contains(domain)) BY_DOMAIN.put(domain, country);
      }
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private Countries() {}

  public static Optional<Country> byFips(String code) {
    return Optional.ofNullable(BY_FIPS.get(code));
  }

  public static Optional<Country> byIso3(String code) {
    return Optional.ofNullable(BY_ISO3.get(code));
  }

  public static Optional<Country> byDomain(String outlet) {
    return Optional.ofNullable(BY_DOMAIN.get(outlet.substring(outlet.lastIndexOf('.') + 1)));
  }

  public static Collection<Country> all() {
    return BY_ISO3.values();
  }

  /** Country names that occur in an English headline as whole words. */
  public static List<Country> namedIn(String headline) {
    List<Country> named = new ArrayList<>();
    String padded = " " + headline.replaceAll("[^\\p{L}]+", " ") + " ";
    for (Country country : all()) if (padded.contains(" " + country.name() + " ")) named.add(country);
    return named;
  }
}
