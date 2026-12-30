package atlas.geo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import atlas.feed.Article.Place;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class GeographyTest {
  private static Place country(String fips, int offset) {
    return new Place(fips, fips, false, 0, 0, offset);
  }

  private static Place town(String fips, int offset) {
    return new Place(fips, "1", true, 0, 0, offset);
  }

  @Test
  void fipsIsNotIso() {
    assertEquals("CHE", Countries.byFips("SZ").orElseThrow().iso3()); // SZ is Eswatini in ISO
    assertEquals("AUS", Countries.byFips("AS").orElseThrow().iso3()); // AS is American Samoa in ISO
    assertEquals(Countries.byFips("WE"), Countries.byFips("GZ"));
    assertEquals(Optional.empty(), Countries.byFips("OS")); // the oceans
  }

  @Test
  void domainsPlaceOutletsUnlessTheyAreSoldToAnyone() {
    assertEquals("GBR", Countries.byDomain("bbc.co.uk").orElseThrow().iso3());
    assertEquals(Optional.empty(), Countries.byDomain("twitch.tv"));
    assertEquals(Optional.empty(), Countries.byDomain("example.com"));
  }

  @Test
  void headlinesNameCountriesAsWholeWords() {
    assertEquals(List.of("NER"), Countries.namedIn("Niger's army").stream().map(Countries.Country::iso3).toList());
    assertEquals(List.of("NGA"), Countries.namedIn("Lagos, Nigeria: floods").stream().map(Countries.Country::iso3).toList());
  }

  @Test
  void attentionSumsToOneAndFavoursTheLead() {
    var shares = Focus.DEFAULT.of(List.of(country("IN", 20), country("PK", 60), town("US", 2000)));
    assertEquals("IND", shares.getFirst().iso3());
    assertEquals(1, shares.stream().mapToDouble(Focus.Share::weight).sum(), 1e-6);
    assertTrue(shares.stream().noneMatch(s -> s.iso3().equals("USA")), "a passing mention at the end is dropped");
  }

  @Test
  void noPlacesNoFocus() {
    assertEquals(List.of(), Focus.DEFAULT.of(List.of()));
  }

  @Test
  void outletsLiveWhereTheyWriteAbout() {
    assertEquals(Optional.of("KEN"), Outlets.guess(Map.of("KEN", 30.0, "USA", 12.0)));
    assertEquals(Optional.empty(), Outlets.guess(Map.of("KEN", 3.0)));
    assertEquals(Optional.empty(), Outlets.guess(Map.of("KEN", 10.0, "USA", 10.0, "FRA", 10.0)));
  }
}
