package atlas.geo;

import atlas.store.Warehouse;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Where each outlet is based, which decides whether coverage counts as the world's attention or a country
 * talking about itself. A national domain settles it. For the rest, an outlet is taken to live in the country
 * it writes about most, a guess that {@code atlas evaluate homes} checks against outlets whose domain is known.
 */
public final class Outlets {
  private static final double MINIMUM_ARTICLES = 5;
  private static final double MINIMUM_SHARE = 0.4;

  private Outlets() {}

  /** Outlet to ISO3 code. Outlets with too little evidence are absent. */
  public static Map<String, String> homes(Warehouse warehouse) throws SQLException {
    Map<String, String> homes = new HashMap<>();
    coverage(warehouse).forEach((outlet, coverage) ->
        Countries.byDomain(outlet).map(Countries.Country::iso3).or(() -> guess(coverage)).ifPresent(home -> homes.put(outlet, home)));
    return homes;
  }

  /** For every outlet, how many articles' worth of attention it gave each country. */
  public static Map<String, Map<String, Double>> coverage(Warehouse warehouse) throws SQLException {
    Map<String, Map<String, Double>> coverage = new HashMap<>();
    warehouse.query(
        "SELECT outlet, country, sum(share) FROM articles JOIN focus ON article = id GROUP BY ALL",
        row -> coverage.computeIfAbsent(row.getString(1), k -> new HashMap<>()).put(row.getString(2), row.getDouble(3)));
    return coverage;
  }

  public static Optional<String> guess(Map<String, Double> coverage) {
    double total = coverage.values().stream().mapToDouble(Double::doubleValue).sum();
    if (total < MINIMUM_ARTICLES) return Optional.empty();
    return coverage.entrySet().stream().max(Map.Entry.comparingByValue())
        .filter(top -> top.getValue() >= MINIMUM_SHARE * total).map(Map.Entry::getKey);
  }
}
