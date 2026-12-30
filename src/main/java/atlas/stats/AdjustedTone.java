package atlas.stats;

import java.util.Arrays;
import java.util.SplittableRandom;
import java.util.stream.IntStream;

/**
 * Separates how a country is written about from who is doing the writing. Some outlets are gloomy about
 * everything, and each country is covered by its own mix of outlets, so a plain average confuses the two.
 * This fits
 *
 * <pre>  tone(article) = mean + outlet effect + sum over countries of share x country effect + noise</pre>
 *
 * by ridge regression, which pulls effects with little evidence toward zero. The normal equations have one
 * unknown per outlet and country and are never formed: conjugate gradients only needs their product with a
 * vector, which is one pass over the articles.
 */
public final class AdjustedTone {
  /** Articles in compressed rows: article {@code i} covers {@code country[start[i] .. start[i + 1] - 1]}. */
  public record Data(float[] tone, int[] outlet, int[] start, int[] country, float[] share, int outlets, int countries) {
    public int size() {
      return tone.length;
    }
  }

  /** @param country expected tone for each country from an average outlet, on the scale of the input */
  public record Fit(double mean, double[] outlet, double[] country) {
    public double predict(Data data, int article) {
      double sum = mean + outlet[data.outlet[article]];
      for (int k = data.start[article]; k < data.start[article + 1]; k++) sum += data.share[k] * country[data.country[k]];
      return sum;
    }
  }

  public record Interval(double low, double high) {}

  private final double outletRidge;
  private final double countryRidge;

  public AdjustedTone(double outletRidge, double countryRidge) {
    this.outletRidge = outletRidge;
    this.countryRidge = countryRidge;
  }

  /** @param weight one weight per article; zero leaves an article out */
  public Fit fit(Data data, float[] weight) {
    int size = 1 + data.outlets + data.countries;
    double[] ridge = new double[size];
    Arrays.fill(ridge, 1, 1 + data.outlets, outletRidge);
    Arrays.fill(ridge, 1 + data.outlets, size, countryRidge);
    double[] diagonal = ridge.clone();
    double[] right = new double[size];
    for (int i = 0; i < data.size(); i++) {
      double w = weight[i];
      if (w != 0) scatter(data, i, w * data.tone[i], right);
      diagonal[0] += w;
      diagonal[1 + data.outlet[i]] += w;
      for (int k = data.start[i]; k < data.start[i + 1]; k++) diagonal[1 + data.outlets + data.country[k]] += w * data.share[k] * data.share[k];
    }
    for (int j = 0; j < size; j++) if (diagonal[j] == 0) diagonal[j] = 1;
    double[] x = solve(data, weight, ridge, diagonal, right);
    return new Fit(x[0], Arrays.copyOfRange(x, 1, 1 + data.outlets), Arrays.copyOfRange(x, 1 + data.outlets, size));
  }

  /** Jacobi-preconditioned conjugate gradients on (X'WX + ridge) x = right. */
  private static double[] solve(Data data, float[] weight, double[] ridge, double[] diagonal, double[] right) {
    int size = right.length;
    double[] x = new double[size];
    double[] residual = right.clone();
    double[] direction = new double[size];
    double[] product = new double[size];
    double previous = 0;
    double target = 1e-16 * energy(residual, diagonal);
    for (int step = 0; step < 500; step++) {
      double energy = energy(residual, diagonal);
      if (energy <= target) break;
      double momentum = step == 0 ? 0 : energy / previous;
      for (int j = 0; j < size; j++) direction[j] = residual[j] / diagonal[j] + momentum * direction[j];
      for (int j = 0; j < size; j++) product[j] = ridge[j] * direction[j];
      for (int i = 0; i < data.size(); i++) {
        if (weight[i] == 0) continue;
        double value = direction[0] + direction[1 + data.outlet[i]];
        for (int k = data.start[i]; k < data.start[i + 1]; k++) value += data.share[k] * direction[1 + data.outlets + data.country[k]];
        scatter(data, i, weight[i] * value, product);
      }
      double curvature = 0;
      for (int j = 0; j < size; j++) curvature += direction[j] * product[j];
      double length = energy / curvature;
      for (int j = 0; j < size; j++) {
        x[j] += length * direction[j];
        residual[j] -= length * product[j];
      }
      previous = energy;
    }
    return x;
  }

  private static double energy(double[] residual, double[] diagonal) {
    double sum = 0;
    for (int j = 0; j < residual.length; j++) sum += residual[j] * residual[j] / diagonal[j];
    return sum;
  }

  private static void scatter(Data data, int article, double value, double[] into) {
    into[0] += value;
    into[1 + data.outlet[article]] += value;
    for (int k = data.start[article]; k < data.start[article + 1]; k++) into[1 + data.outlets + data.country[k]] += data.share[k] * value;
  }

  /** The plain share-weighted average tone of each country; NaN where nothing was written. */
  public static double[] plainMeans(Data data, float[] weight) {
    double[] sum = new double[data.countries];
    double[] total = new double[data.countries];
    for (int i = 0; i < data.size(); i++) {
      for (int k = data.start[i]; k < data.start[i + 1]; k++) {
        sum[data.country[k]] += weight[i] * data.share[k] * data.tone[i];
        total[data.country[k]] += weight[i] * data.share[k];
      }
    }
    for (int c = 0; c < sum.length; c++) sum[c] /= total[c];
    return sum;
  }

  /**
   * 95% intervals for mean plus country effect. Whole outlets are resampled, not articles: a hundred articles
   * from one newsroom are not a hundred independent opinions.
   */
  public Interval[] bootstrap(Data data, int replicates, long seed) {
    double[][] draws = IntStream.range(0, replicates).parallel().mapToObj(replicate -> {
      var random = new SplittableRandom(seed + replicate);
      float[] byOutlet = new float[data.outlets];
      for (int i = 0; i < data.outlets; i++) byOutlet[random.nextInt(data.outlets)]++;
      float[] weight = new float[data.size()];
      for (int i = 0; i < weight.length; i++) weight[i] = byOutlet[data.outlet[i]];
      Fit fit = fit(data, weight);
      return Arrays.stream(fit.country).map(effect -> effect + fit.mean).toArray();
    }).toArray(double[][]::new);
    Interval[] intervals = new Interval[data.countries];
    for (int c = 0; c < data.countries; c++) {
      int column = c;
      double[] sorted = Arrays.stream(draws).mapToDouble(draw -> draw[column]).sorted().toArray();
      intervals[c] = new Interval(sorted[(int) (0.025 * (replicates - 1))], sorted[(int) Math.ceil(0.975 * (replicates - 1))]);
    }
    return intervals;
  }
}
