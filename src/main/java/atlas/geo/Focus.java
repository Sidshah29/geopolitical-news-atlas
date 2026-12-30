package atlas.geo;

import atlas.feed.Article.Place;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Divides one article's attention between the countries it mentions. Shares sum to one, so a story that lists
 * twenty countries counts no more than a story about one. A mention weighs less the later it comes.
 *
 * @param halfLife characters after which a mention counts half as much
 */
public record Focus(double halfLife) {
  /** Chosen on the first week by {@code atlas evaluate focus}. */
  public static final Focus DEFAULT = new Focus(800);

  private static final double MINIMUM = 0.1;

  public record Share(String iso3, float weight) {}

  public List<Share> of(List<Place> places) {
    Map<String, Double> byCountry = new HashMap<>();
    double total = 0;
    for (Place place : places) {
      var country = Countries.byFips(place.fips());
      if (country.isEmpty()) continue;
      double weight = Math.exp(-Math.log(2) * place.offset() / halfLife) + 1e-6; // late mentions still break ties
      byCountry.merge(country.get().iso3(), weight, Double::sum);
      total += weight;
    }
    double least = MINIMUM * total;
    double kept = byCountry.values().stream().filter(weight -> weight >= least).mapToDouble(Double::doubleValue).sum();
    List<Share> shares = new ArrayList<>();
    byCountry.forEach((country, weight) -> {
      if (weight >= least) shares.add(new Share(country, (float) (weight / kept)));
    });
    shares.sort((a, b) -> a.weight != b.weight ? Float.compare(b.weight, a.weight) : a.iso3.compareTo(b.iso3));
    return shares;
  }
}
