package atlas.feed;

import java.time.LocalDateTime;
import java.util.List;

/**
 * One news article as the Global Knowledge Graph describes it. The text itself is never published, so
 * everything downstream works from this record: what was mentioned, and at which character it was mentioned.
 */
public record Article(
    String url,
    String outlet,
    String language,
    LocalDateTime at,
    String headline,
    int words,
    float gdeltTone,
    List<Place> places,
    List<Theme> themes,
    List<String> people,
    List<String> organisations) {

  /** A place mention. {@code precise} marks a city or region rather than a whole country. */
  public record Place(String fips, String feature, boolean precise, float lat, float lon, int offset) {}

  /** A theme mention, by the hash of its code: codes are only ever compared, never shown. */
  public record Theme(long code, int offset) {}
}
