package atlas.stats;

/**
 * How far coverage of a country has risen above its own recent level. The raw ratio of observed to expected is
 * useless for ranking: two articles about Nauru where 0.1 were expected is a ratio of twenty. Treating counts
 * as Poisson with a gamma prior centred on "nothing unusual" gives a posterior for the true ratio, and ranking
 * by its lower 5% limit asks how large a rise the evidence can actually support.
 */
public final class Surprise {
  /** Prior strength in articles: below about this many expected, evidence has to be strong. */
  private static final double PRIOR = 10;
  /** News arrives in clumps, so counts vary more than Poisson; evidence is discounted by this factor. */
  private static final double CLUMPING = 4;

  private Surprise() {}

  /** The ratio of true to expected coverage that is exceeded with 95% probability. */
  public static double supported(double observed, double expected) {
    double shape = observed / CLUMPING + PRIOR;
    double rate = expected / CLUMPING + PRIOR;
    // Wilson-Hilferty: the cube root of a gamma variable is very nearly normal.
    double spread = 1 / (9 * shape);
    double root = 1 - spread - 1.6448536 * Math.sqrt(spread);
    return shape * root * root * root / rate;
  }
}
