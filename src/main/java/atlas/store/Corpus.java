package atlas.store;

import atlas.stats.AdjustedTone;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The located, scored, non-reprinted articles in the form the regression wants, with the names behind each index. */
public record Corpus(AdjustedTone.Data data, List<String> countries, List<String> outlets) {
  /** Penalties chosen on held-out articles by {@code atlas evaluate adjustment}. */
  public static final double OUTLET_RIDGE = 10, COUNTRY_RIDGE = 30;
  public static final AdjustedTone ESTIMATOR = new AdjustedTone(OUTLET_RIDGE, COUNTRY_RIDGE);

  /** @param measure {@code model} for the transformer's reading of the headline, {@code gdelt} for GDELT's word count over the body */
  public static Corpus load(Warehouse warehouse, String measure) throws SQLException {
    String tone = switch (measure) {
      case "model" -> "SELECT article, score FROM tone";
      case "gdelt" -> "SELECT id AS article, greatest(-1, least(1, gdelt_tone / 10)) AS score FROM articles";
      default -> throw new IllegalArgumentException(measure);
    };
    Map<String, Integer> countries = new HashMap<>();
    Map<String, Integer> outlets = new HashMap<>();
    List<String> countryNames = new ArrayList<>();
    List<String> outletNames = new ArrayList<>();
    List<Float> tones = new ArrayList<>();
    List<Integer> outlet = new ArrayList<>();
    List<Integer> start = new ArrayList<>();
    List<Integer> country = new ArrayList<>();
    List<Float> share = new ArrayList<>();
    long[] previous = {0};
    warehouse.query(
        "SELECT id, outlet, score, country, share FROM articles JOIN (" + tone + ") t ON t.article = id "
            + "JOIN focus f ON f.article = id WHERE reprint_of IS NULL ORDER BY id, share DESC, country",
        row -> {
          if (row.getLong(1) != previous[0]) {
            previous[0] = row.getLong(1);
            start.add(country.size());
            tones.add(row.getFloat(3));
            outlet.add(index(outlets, outletNames, row.getString(2)));
          }
          country.add(index(countries, countryNames, row.getString(4)));
          share.add(row.getFloat(5));
          return null;
        });
    start.add(country.size());
    var data = new AdjustedTone.Data(floats(tones), ints(outlet), ints(start), ints(country), floats(share), outletNames.size(), countryNames.size());
    return new Corpus(data, countryNames, outletNames);
  }

  private static int index(Map<String, Integer> indices, List<String> names, String name) {
    return indices.computeIfAbsent(name, n -> {
      names.add(n);
      return names.size() - 1;
    });
  }

  private static int[] ints(List<Integer> values) {
    return values.stream().mapToInt(Integer::intValue).toArray();
  }

  private static float[] floats(List<Float> values) {
    float[] array = new float[values.size()];
    for (int i = 0; i < array.length; i++) array[i] = values.get(i);
    return array;
  }
}
