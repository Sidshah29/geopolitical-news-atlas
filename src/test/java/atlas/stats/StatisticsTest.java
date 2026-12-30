package atlas.stats;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

class StatisticsTest {
  private static final double[] COUNTRY = {-0.4, 0.0, 0.3};

  /** Gloomy outlets (the even ones) write mostly about country 2, whose true effect is the highest. */
  private static AdjustedTone.Data confounded(int size, int outlets) {
    var random = new SplittableRandom(2);
    float[] tone = new float[size];
    float[] share = new float[size];
    int[] outlet = new int[size], start = new int[size + 1], country = new int[size];
    for (int i = 0; i < size; i++) {
      outlet[i] = random.nextInt(outlets);
      boolean gloomy = outlet[i] % 2 == 0;
      country[i] = random.nextDouble() < 0.8 ? (gloomy ? 2 : random.nextInt(2)) : random.nextInt(3);
      share[i] = 1;
      start[i + 1] = i + 1;
      tone[i] = (float) (COUNTRY[country[i]] + (gloomy ? -0.6 : 0.6) + (random.nextDouble() - 0.5) * 0.4);
    }
    return new AdjustedTone.Data(tone, outlet, start, country, share, outlets, 3);
  }

  private static float[] ones(int size) {
    float[] weight = new float[size];
    Arrays.fill(weight, 1);
    return weight;
  }

  @Test
  void undoesWhoIsWriting() {
    var data = confounded(20_000, 40);
    double[] plain = AdjustedTone.plainMeans(data, ones(data.size()));
    assertTrue(plain[2] < plain[1], "the plain average ranks the best-covered country below a neutral one");
    double[] fitted = new AdjustedTone(1, 1).fit(data, ones(data.size())).country();
    assertEquals(COUNTRY[2] - COUNTRY[1], fitted[2] - fitted[1], 0.02);
    assertEquals(COUNTRY[1] - COUNTRY[0], fitted[1] - fitted[0], 0.02);
  }

  /** Conjugate gradients against Gaussian elimination on the explicit normal equations. */
  @Test
  void solverMatchesDirectSolution() {
    var data = confounded(300, 8);
    float[] weight = ones(data.size());
    for (int i = 0; i < weight.length; i++) weight[i] = i % 4;
    int n = 1 + 8 + 3;
    double[][] system = new double[n][n + 1];
    for (int j = 1; j < n; j++) system[j][j] = j <= 8 ? 2 : 5;
    for (int i = 0; i < data.size(); i++) {
      int[] on = {0, 1 + data.outlet()[i], 9 + data.country()[i]};
      for (int a : on) {
        for (int b : on) system[a][b] += weight[i];
        system[a][n] += weight[i] * data.tone()[i];
      }
    }
    for (int p = 0; p < n; p++) for (int r = 0; r < n; r++) {
      if (r == p) continue;
      double factor = system[r][p] / system[p][p];
      for (int c = p; c <= n; c++) system[r][c] -= factor * system[p][c];
    }
    double[] exact = new double[n];
    for (int j = 0; j < n; j++) exact[j] = system[j][n] / system[j][j];
    var fit = new AdjustedTone(2, 5).fit(data, weight);
    assertEquals(exact[0], fit.mean(), 1e-6);
    assertArrayEquals(Arrays.copyOfRange(exact, 1, 9), fit.outlet(), 1e-6);
    assertArrayEquals(Arrays.copyOfRange(exact, 9, 12), fit.country(), 1e-6);
  }

  @Test
  void intervalsHoldTheEstimateAndRepeat() {
    var data = confounded(3000, 60);
    var estimator = new AdjustedTone(1, 1);
    var fit = estimator.fit(data, ones(data.size()));
    var intervals = estimator.bootstrap(data, 100, 7);
    for (int c = 0; c < 3; c++) {
      double value = fit.mean() + fit.country()[c];
      assertTrue(intervals[c].low() <= value && value <= intervals[c].high());
    }
    assertArrayEquals(intervals, estimator.bootstrap(data, 100, 7));
  }

  @Test
  void surpriseNeedsEvidence() {
    assertTrue(Surprise.supported(2, 0.1) < 1, "two articles about nowhere are not news");
    assertTrue(Surprise.supported(400, 100) > 2);
    assertTrue(Surprise.supported(4000, 1000) > Surprise.supported(400, 100), "same ratio, more evidence");
    assertTrue(Surprise.supported(100, 100) < 1);
  }
}
