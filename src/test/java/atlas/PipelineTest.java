package atlas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import atlas.feed.Feed;
import atlas.feed.Slice;
import atlas.serve.Server;
import atlas.serve.Views;
import atlas.store.Warehouse;
import atlas.story.Stories;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The whole path from GDELT files to HTTP answers, on six small slices and no network. */
class PipelineTest {
  private static final String ROWS = "SELECT id, seen, story, reprint_of FROM articles ORDER BY id";

  @TempDir Path directory;
  private List<Slice> slices;
  private Feed feed;

  @BeforeEach
  void publish() throws Exception {
    slices = Slice.range(Samples.NOON, Samples.NOON.plusHours(6), Duration.ofHours(2));
    Path raw = Files.createDirectories(directory.resolve("raw"));
    for (Slice slice : slices) {
      String name = slice.fileName(Slice.Table.GKG);
      List<String> rows = new ArrayList<>();
      for (int i = 0; i < 60; i++) {
        String outlet = slice.translated() ? "outlet" + i + ".de" : "outlet" + i + ".co.uk";
        rows.add(Samples.row(i + (slice.translated() ? 100 : 0) + slice.at().getHour() * 1000, i % 12, name.substring(0, 14), outlet, slice.translated() ? "deu" : "eng"));
      }
      Samples.zip(raw.resolve(name), rows);
    }
    feed = new Feed(raw);
  }

  private int ingest(Warehouse warehouse, Path checkpoint, List<Slice> wanted) throws Exception {
    return new Pipeline(feed, warehouse, checkpoint, Stories.Settings.DEFAULT).run(wanted, line -> {});
  }

  private static List<String> contents(Warehouse warehouse) throws Exception {
    return warehouse.query(ROWS, row -> row.getLong(1) + " " + row.getString(2) + " " + row.getInt(3) + " " + row.getString(4));
  }

  @Test
  void ingestIsRepeatableAndSurvivesACrash() throws Exception {
    try (var whole = new Warehouse(null); var broken = new Warehouse(null)) {
      assertEquals(6, ingest(whole, directory.resolve("whole.bin"), slices));
      assertEquals(360, contents(whole).size());
      assertEquals(0, ingest(whole, directory.resolve("whole.bin"), slices), "nothing is stored twice");

      Path checkpoint = directory.resolve("broken.bin");
      ingest(broken, checkpoint, slices.subList(0, 3)); // stops between the two streams of one timestamp
      byte[] saved = Files.readAllBytes(checkpoint);
      ingest(broken, checkpoint, slices);
      Files.write(checkpoint, saved); // the later rows were stored, but the process died before its checkpoint
      assertEquals(3, ingest(broken, checkpoint, slices));
      assertEquals(contents(whole), contents(broken));
    }
  }

  @Test
  void storiesCrossTheLanguageLine() throws Exception {
    try (var warehouse = new Warehouse(null)) {
      ingest(warehouse, directory.resolve("c.bin"), slices);
      long mixed = warehouse.one("SELECT count(*) FROM (SELECT story FROM articles GROUP BY story HAVING count(DISTINCT language) = 2)", row -> row.getLong(1));
      assertEquals(12, mixed);
    }
  }

  @Test
  void servesTheAtlas() throws Exception {
    try (var warehouse = new Warehouse(null); var client = HttpClient.newHttpClient()) {
      ingest(warehouse, directory.resolve("c.bin"), slices);
      assertTrue(new Views(warehouse, false).stories(20, null, null).stream().allMatch(story -> story.tone() == null), "unscored is not neutral");
      warehouse.execute("INSERT INTO tone SELECT id, -0.25 FROM articles WHERE reprint_of IS NULL");
      var server = new Server(new Views(warehouse, true), 0);
      server.refresh();
      String root = "http://localhost:" + server.start();
      try {
        var atlas = Server.JSON.readTree(unzip(get(client, root + "/data/atlas.json")));
        assertEquals(360, atlas.at("/coverage/articles").asInt());
        assertEquals(3, atlas.get("buckets").size() / 2 + 1);
        for (var country : atlas.get("countries")) {
          assertEquals(-0.25, country.get("tone").asDouble(), 0.01, "every headline has this tone, so every country must");
        }
        double foreign = 0;
        for (var country : atlas.get("countries")) foreign += country.get("foreignReports").asDouble();
        assertEquals(360, foreign, 0.5, "British and German outlets on India and France: all attention is foreign");

        var page = get(client, root + "/");
        assertEquals(200, page.statusCode());
        var again = client.send(HttpRequest.newBuilder(URI.create(root + "/")).header("If-None-Match", page.headers().firstValue("ETag").orElseThrow()).build(), HttpResponse.BodyHandlers.discarding());
        assertEquals(304, again.statusCode());

        assertEquals(5, Server.JSON.readTree(unzip(get(client, root + "/api/stories?limit=5&country=IND"))).size());
        assertEquals(0, Server.JSON.readTree(unzip(get(client, root + "/api/stories?q=%27%3B+DROP+TABLE+articles%3B--"))).size());
        assertEquals(400, get(client, root + "/api/stories?limit=many").statusCode());
        assertEquals(404, get(client, root + "/../atlas/Atlas.class").statusCode());
        assertEquals(405, client.send(HttpRequest.newBuilder(URI.create(root + "/")).DELETE().build(), HttpResponse.BodyHandlers.discarding()).statusCode());

        var events = client.send(HttpRequest.newBuilder(URI.create(root + "/events")).build(), HttpResponse.BodyHandlers.ofLines());
        Thread.sleep(200);
        server.refresh();
        assertTrue(events.body().filter(line -> line.startsWith("event")).findFirst().orElseThrow().endsWith("refresh"));
      } finally {
        server.stop();
      }
    }
  }

  private static HttpResponse<byte[]> get(HttpClient client, String url) throws Exception {
    return client.send(HttpRequest.newBuilder(URI.create(url)).build(), HttpResponse.BodyHandlers.ofByteArray());
  }

  private static byte[] unzip(HttpResponse<byte[]> response) throws Exception {
    return new java.util.zip.GZIPInputStream(new java.io.ByteArrayInputStream(response.body())).readAllBytes();
  }
}
