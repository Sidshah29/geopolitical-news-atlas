package atlas.feed;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import java.util.zip.ZipInputStream;

/** Fetches GDELT files into a local cache. A file is either absent or complete: it is moved in when whole. */
public final class Feed {
  // GDELT's own index still lists http:// addresses, which now answer with an empty redirect.
  private static final URI BASE = URI.create("https://data.gdeltproject.org/gdeltv2/");
  private static final int ATTEMPTS = 5;

  private final HttpClient http =
      HttpClient.newBuilder()
          .connectTimeout(Duration.ofSeconds(20))
          .followRedirects(HttpClient.Redirect.NORMAL)
          .build();
  private final Path cache;

  public Feed(Path cache) throws IOException {
    this.cache = Files.createDirectories(cache);
  }

  /** The cached file, downloading it first if needed. Empty when GDELT never published the slice. */
  public Optional<Path> fetch(Slice slice, Slice.Table table) throws IOException, InterruptedException {
    String name = slice.fileName(table);
    Path file = cache.resolve(name);
    if (Files.exists(file)) return Optional.of(file);
    Path partial = Files.createTempFile(cache, name, ".part");
    try {
      HttpRequest request = HttpRequest.newBuilder(BASE.resolve(name)).timeout(Duration.ofMinutes(3)).build();
      for (int attempt = 1; ; attempt++) {
        try {
          var response = http.send(request, HttpResponse.BodyHandlers.ofFile(partial));
          if (response.statusCode() == 404) return Optional.empty();
          long expected = response.headers().firstValueAsLong("content-length").orElse(-1);
          if (response.statusCode() != 200) throw new IOException("HTTP " + response.statusCode() + " for " + name);
          if (expected >= 0 && expected != Files.size(partial)) throw new IOException("Truncated: " + name);
          Files.move(partial, file, StandardCopyOption.ATOMIC_MOVE);
          return Optional.of(file);
        } catch (IOException e) {
          if (attempt == ATTEMPTS) throw e;
          Thread.sleep((1L << attempt) * 250 + ThreadLocalRandom.current().nextInt(250));
        }
      }
    } finally {
      Files.deleteIfExists(partial);
    }
  }

  /** The timestamp of the newest slice in a stream. */
  public LocalDateTime latest(boolean translated) throws IOException, InterruptedException {
    String index = translated ? "lastupdate-translation.txt" : "lastupdate.txt";
    var request = HttpRequest.newBuilder(BASE.resolve(index)).timeout(Duration.ofSeconds(30)).build();
    var response = http.send(request, HttpResponse.BodyHandlers.ofString());
    if (response.statusCode() != 200) throw new IOException("HTTP " + response.statusCode() + " for " + index);
    String body = response.body();
    int name = body.indexOf("/gdeltv2/");
    if (name < 0) throw new IOException("Unexpected index: " + index);
    return Slice.parseStamp(body.substring(name + 9, name + 23));
  }

  /** The single entry of a GDELT zip, ready to read. */
  public static InputStream open(Path file) throws IOException {
    ZipInputStream zip = new ZipInputStream(new BufferedInputStream(Files.newInputStream(file), 1 << 16));
    if (zip.getNextEntry() == null) {
      zip.close();
      throw new IOException("Empty archive: " + file);
    }
    return zip;
  }
}
