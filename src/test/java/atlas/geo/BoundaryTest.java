package atlas.geo;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The map shows India as the Government of India does, and each place belongs to one country only. */
class BoundaryTest {
  private final JsonNode map;
  private final List<double[][]> arcs = new ArrayList<>();

  BoundaryTest() throws Exception {
    try (var in = BoundaryTest.class.getResourceAsStream("/web/vendor/countries.json")) {
      map = new ObjectMapper().readTree(in);
    }
    JsonNode scale = map.at("/transform/scale"), shift = map.at("/transform/translate");
    for (JsonNode arc : map.get("arcs")) {
      double[][] points = new double[arc.size()][];
      long x = 0, y = 0;
      for (int i = 0; i < points.length; i++) {
        x += arc.get(i).get(0).asLong();
        y += arc.get(i).get(1).asLong();
        points[i] = new double[] {x * scale.get(0).asDouble() + shift.get(0).asDouble(), y * scale.get(1).asDouble() + shift.get(1).asDouble()};
      }
      arcs.add(points);
    }
  }

  /** Even-odd over every arc of the country; the direction of an arc does not matter to a crossing count. */
  private boolean covers(JsonNode arcsOf, double lon, double lat) {
    if (arcsOf.isArray()) {
      boolean inside = false;
      for (JsonNode part : arcsOf) inside ^= covers(part, lon, lat);
      return inside;
    }
    int index = arcsOf.asInt();
    double[][] p = arcs.get(index < 0 ? ~index : index);
    boolean inside = false;
    for (int i = 1; i < p.length; i++) {
      double[] a = p[i - 1], b = p[i];
      if ((a[1] > lat) != (b[1] > lat) && lon < (b[0] - a[0]) * (lat - a[1]) / (b[1] - a[1]) + a[0]) inside = !inside;
    }
    return inside;
  }

  private void at(String country, String place, double lon, double lat) {
    List<String> found = new ArrayList<>();
    for (JsonNode shape : map.at("/objects/countries/geometries")) {
      if (shape.has("arcs") && covers(shape.get("arcs"), lon, lat)) found.add(shape.at("/properties/name").asText());
    }
    assertEquals(List.of(country), found, place);
  }

  @Test
  void indiaIsDrawnAsItsGovernmentDrawsIt() {
    at("India", "Srinagar", 74.80, 34.08);
    at("India", "Muzaffarabad", 73.47, 34.37);
    at("India", "Mirpur", 73.75, 33.15);
    at("India", "Gilgit", 74.30, 35.92);
    at("India", "Hunza", 74.66, 36.32);
    at("India", "Skardu", 75.60, 35.30);
    at("India", "Siachen", 77.10, 35.50);
    at("India", "Shaksgam", 76.50, 36.20);
    at("India", "Aksai Chin", 79.30, 35.20);
    at("India", "Demchok", 79.45, 32.70);
    at("India", "Kalapani", 80.95, 30.20);
    at("India", "Tawang", 91.90, 27.60);
    at("India", "Itanagar", 93.60, 27.10);
    at("India", "Walong", 97.00, 28.10);
    at("India", "Port Blair", 92.73, 11.65);
    at("India", "Kavaratti", 72.637, 10.565);
  }

  @Test
  void neighboursKeepTheRest() {
    at("Pakistan", "Islamabad", 73.05, 33.70);
    at("Pakistan", "Lahore", 74.30, 31.50);
    at("Afghanistan", "Wakhan", 73.50, 37.00);
    at("China", "Lhasa", 91.10, 29.60);
    at("China", "Kashgar", 76.00, 39.40);
    at("Nepal", "Kathmandu", 85.30, 27.70);
    at("Bhutan", "Thimphu", 89.60, 27.50);
    at("Bangladesh", "Dhaka", 90.40, 23.80);
  }
}
