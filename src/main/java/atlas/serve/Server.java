package atlas.serve;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.zip.CRC32C;
import java.util.zip.GZIPOutputStream;

/**
 * The web side, on the JDK's own HTTP server with a virtual thread per request. The two views are computed once
 * per refresh and kept compressed in memory, so serving them costs a copy; only story searches reach DuckDB.
 */
public final class Server {
  public static final ObjectMapper JSON = new ObjectMapper().setDefaultPropertyInclusion(JsonInclude.Include.NON_NULL);
  public static final int STORIES = 600;

  private static final Map<String, String> TYPES = Map.of("html", "text/html; charset=utf-8", "js", "text/javascript; charset=utf-8",
      "css", "text/css; charset=utf-8", "json", "application/json", "svg", "image/svg+xml", "txt", "text/plain; charset=utf-8");

  private record Page(String type, byte[] zipped, String etag) {}

  private final Views views;
  private final HttpServer http;
  private final Map<String, Page> pages = new ConcurrentHashMap<>();
  private final Set<BlockingQueue<String>> listeners = ConcurrentHashMap.newKeySet();

  public Server(Views views, int port) throws IOException {
    this.views = views;
    http = HttpServer.create(new InetSocketAddress(port), 0);
    http.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    http.createContext("/", guarded(this::file));
    http.createContext("/api/stories", guarded(this::stories));
    http.createContext("/events", guarded(this::events));
  }

  public int start() {
    http.start();
    return http.getAddress().getPort();
  }

  public void stop() {
    http.stop(0);
  }

  /** Recomputes both views, then tells every open page to fetch them. */
  public void refresh() throws Exception {
    byte[] atlas = JSON.writeValueAsBytes(views.atlas());
    byte[] stories = JSON.writeValueAsBytes(views.stories(STORIES, null, null));
    pages.put("/data/atlas.json", page("json", atlas));
    pages.put("/data/stories.json", page("json", stories));
    for (var listener : listeners) listener.offer("refresh");
  }

  private void file(HttpExchange exchange) throws IOException {
    String path = exchange.getRequestURI().getPath();
    if (path.endsWith("/")) path += "index.html";
    Page page = pages.get(path);
    if (page == null && !path.contains("..") && !path.startsWith("/data/")) {
      try (var in = Server.class.getResourceAsStream("/web" + path)) {
        if (in != null) pages.put(path, page = page(path.substring(path.lastIndexOf('.') + 1), in.readAllBytes()));
      }
    }
    if (page == null) {
      fail(exchange, 404, "Not found");
      return;
    }
    exchange.getResponseHeaders().set("ETag", page.etag);
    exchange.getResponseHeaders().set("Cache-Control", "no-cache");
    if (page.etag.equals(exchange.getRequestHeaders().getFirst("If-None-Match"))) exchange.sendResponseHeaders(304, -1);
    else send(exchange, page);
  }

  /** {@code /api/stories?country=IND&q=ceasefire&limit=20} */
  private void stories(HttpExchange exchange) throws Exception {
    Map<String, String> query = new HashMap<>();
    String raw = exchange.getRequestURI().getRawQuery();
    if (raw != null) for (String pair : raw.split("&")) {
      int equals = pair.indexOf('=');
      if (equals > 0) query.put(pair.substring(0, equals), URLDecoder.decode(pair.substring(equals + 1), StandardCharsets.UTF_8));
    }
    int limit;
    try {
      limit = Integer.parseInt(query.getOrDefault("limit", "20"));
    } catch (NumberFormatException e) {
      limit = 0;
    }
    if (limit < 1 || limit > 100) {
      fail(exchange, 400, "limit must be a number from 1 to 100");
      return;
    }
    send(exchange, page("json", JSON.writeValueAsBytes(views.stories(limit, query.get("country"), query.get("q")))));
  }

  /** Server-sent events: one line whenever the data changes, and a comment now and then to notice dead clients. */
  private void events(HttpExchange exchange) throws IOException, InterruptedException {
    var queue = new ArrayBlockingQueue<String>(4);
    exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
    exchange.getResponseHeaders().set("Cache-Control", "no-store");
    exchange.sendResponseHeaders(200, 0);
    listeners.add(queue);
    try (OutputStream out = exchange.getResponseBody()) {
      while (true) {
        String event = queue.poll(20, TimeUnit.SECONDS);
        out.write((event == null ? ":\n\n" : "event: " + event + "\ndata: {}\n\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
      }
    } catch (IOException gone) {
      // the reader closed the page
    } finally {
      listeners.remove(queue);
    }
  }

  @FunctionalInterface
  private interface Handler {
    void handle(HttpExchange exchange) throws Exception;
  }

  private static HttpHandler guarded(Handler handler) {
    return exchange -> {
      try (exchange) {
        if (!exchange.getRequestMethod().equals("GET")) fail(exchange, 405, "Only GET is supported");
        else handler.handle(exchange);
      } catch (Exception e) {
        if (e instanceof IOException && exchange.getResponseCode() >= 0) return; // the reader left before the end
        System.getLogger("atlas").log(System.Logger.Level.WARNING, exchange.getRequestURI().toString(), e);
        if (exchange.getResponseCode() < 0) fail(exchange, 500, "Internal error");
      }
    };
  }

  private static void fail(HttpExchange exchange, int status, String message) throws IOException {
    byte[] body = JSON.writeValueAsBytes(Map.of("error", message));
    exchange.getResponseHeaders().set("Content-Type", TYPES.get("json"));
    exchange.sendResponseHeaders(status, body.length);
    exchange.getResponseBody().write(body);
  }

  private static void send(HttpExchange exchange, Page page) throws IOException {
    exchange.getResponseHeaders().set("Content-Type", page.type);
    exchange.getResponseHeaders().set("Content-Encoding", "gzip");
    exchange.sendResponseHeaders(200, page.zipped.length);
    exchange.getResponseBody().write(page.zipped);
  }

  private static Page page(String extension, byte[] body) throws IOException {
    var bytes = new ByteArrayOutputStream();
    try (var gzip = new GZIPOutputStream(bytes)) {
      gzip.write(body);
    }
    var checksum = new CRC32C();
    checksum.update(body);
    String etag = '"' + HexFormat.of().toHexDigits(checksum.getValue()) + '"';
    return new Page(TYPES.getOrDefault(extension, "application/octet-stream"), bytes.toByteArray(), etag);
  }
}
