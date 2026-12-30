package atlas.tone;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Needs the model, which {@code atlas score} downloads; skipped where it is absent. */
class ToneTest {
  private static final Path MODEL = Path.of("data/model");

  @BeforeAll
  static void modelIsHere() {
    assumeTrue(Files.exists(MODEL.resolve("model.onnx")));
  }

  /** Real headlines in 40 languages, with the ids the reference tokenizer gives them. */
  @Test
  void tokensMatchTheReference() throws Exception {
    var tokenizer = new Unigram(MODEL.resolve("tokenizer.json"));
    for (var sample : new ObjectMapper().readTree(ToneTest.class.getResourceAsStream("/tokens.json"))) {
      int[] expected = new ObjectMapper().convertValue(sample.get(1), int[].class);
      assertArrayEquals(expected, tokenizer.encode(sample.get(0).asText(), 512), sample.get(0).asText());
    }
  }

  @Test
  void readsToneAcrossLanguagesWhateverTheBatch() throws Exception {
    try (var model = new ToneModel(MODEL)) {
      var good = List.of("Peace deal brings joy and hope to thousands", "Un gran triunfo: el equipo celebra una victoria maravillosa");
      var bad = List.of("Dozens killed in horrific bomb attack", "Schreckliche Katastrophe: viele Tote bei Explosion");
      for (var tone : model.score(good)) assertTrue(tone.score() > 0.3);
      for (var tone : model.score(bad)) assertTrue(tone.score() < -0.3);
      var together = model.score(List.of(bad.get(0), good.get(1), "x"));
      assertTrue(together[0].score() < 0 && together[1].score() > 0, "results come back in the order given");
    }
  }
}
