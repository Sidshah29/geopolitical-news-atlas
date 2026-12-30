package atlas.store;

import atlas.feed.Article;
import atlas.feed.GkgReader.Tally;
import atlas.feed.Slice;
import atlas.geo.Focus.Share;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import org.duckdb.DuckDBConnection;

/** The DuckDB file. A slice and its articles are written in one transaction, so a crash leaves neither. */
public final class Warehouse implements AutoCloseable {
  /** An article with everything the pipeline worked out about it. */
  public record Entry(long id, Article article, List<Share> focus, OptionalLong reprintOf, int story) {}

  @FunctionalInterface
  public interface RowMapper<T> {
    T map(ResultSet row) throws SQLException;
  }

  private static final String SCHEMA =
      """
      CREATE TABLE IF NOT EXISTS slices (
        seen TIMESTAMP, translated BOOLEAN, read INTEGER, rejected INTEGER, PRIMARY KEY (seen, translated));
      CREATE TABLE IF NOT EXISTS articles (
        id BIGINT, seen TIMESTAMP, url VARCHAR, outlet VARCHAR, language VARCHAR, headline VARCHAR,
        words INTEGER, gdelt_tone REAL, reprint_of BIGINT, story INTEGER);
      CREATE TABLE IF NOT EXISTS focus (article BIGINT, country VARCHAR, share REAL);
      CREATE TABLE IF NOT EXISTS tone (article BIGINT, score REAL);
      CREATE TABLE IF NOT EXISTS homes (outlet VARCHAR, home VARCHAR);
      """;

  private final DuckDBConnection connection;

  public Warehouse(Path file) throws SQLException, IOException {
    if (file != null && file.getParent() != null) Files.createDirectories(file.getParent());
    connection = (DuckDBConnection) DriverManager.getConnection("jdbc:duckdb:" + (file == null ? "" : file));
    execute(SCHEMA);
  }

  public synchronized void append(Slice slice, Tally tally, List<Entry> entries) throws SQLException {
    connection.setAutoCommit(false);
    try {
      try (var appender = connection.createAppender("slices")) {
        appender.beginRow();
        appender.append(slice.at());
        appender.append(slice.translated());
        appender.append(tally.read());
        appender.append(tally.rejected());
        appender.endRow();
      }
      try (var articles = connection.createAppender("articles"); var focus = connection.createAppender("focus")) {
        for (Entry entry : entries) {
          Article a = entry.article;
          articles.beginRow();
          articles.append(entry.id);
          articles.append(a.at());
          articles.append(a.url());
          articles.append(a.outlet());
          articles.append(a.language());
          articles.append(a.headline());
          articles.append(a.words());
          articles.append(a.gdeltTone());
          if (entry.reprintOf.isPresent()) articles.append(entry.reprintOf.getAsLong());
          else articles.appendNull();
          articles.append(entry.story);
          articles.endRow();
          for (Share share : entry.focus) {
            focus.beginRow();
            focus.append(entry.id);
            focus.append(share.iso3());
            focus.append(share.weight());
            focus.endRow();
          }
        }
      }
      connection.commit();
    } catch (SQLException e) {
      connection.rollback();
      throw e;
    } finally {
      connection.setAutoCommit(true);
    }
  }

  public synchronized void appendTone(long[] articles, float[] scores) throws SQLException {
    try (var appender = connection.createAppender("tone")) {
      for (int i = 0; i < articles.length; i++) {
        appender.beginRow();
        appender.append(articles[i]);
        appender.append(scores[i]);
        appender.endRow();
      }
    }
  }

  public synchronized void appendHomes(Map<String, String> homes) throws SQLException {
    try (var appender = connection.createAppender("homes")) {
      for (var home : homes.entrySet()) {
        appender.beginRow();
        appender.append(home.getKey());
        appender.append(home.getValue());
        appender.endRow();
      }
    }
  }

  /** Removes everything after a point in time, so that ingest can be resumed from a checkpoint taken there. */
  public synchronized void rollBackTo(Slice last) throws SQLException {
    String after = last == null ? "true"
        : "seen > TIMESTAMP '%s'%s".formatted(last.at(), last.translated() ? "" : " OR (seen = TIMESTAMP '%s' AND translated)".formatted(last.at()));
    String articlesAfter = last == null ? "true"
        : "seen > TIMESTAMP '%s'%s".formatted(last.at(), last.translated() ? "" : " OR (seen = TIMESTAMP '%s' AND language <> 'eng')".formatted(last.at()));
    execute("BEGIN; DELETE FROM focus WHERE article IN (SELECT id FROM articles WHERE " + articlesAfter + ");"
        + "DELETE FROM tone WHERE article IN (SELECT id FROM articles WHERE " + articlesAfter + ");"
        + "DELETE FROM articles WHERE " + articlesAfter + "; DELETE FROM slices WHERE " + after + "; COMMIT;");
  }

  public Set<Slice> slices() throws SQLException {
    return new HashSet<>(query("SELECT seen, translated FROM slices",
        row -> new Slice(row.getObject(1, LocalDateTime.class), row.getBoolean(2))));
  }

  public synchronized <T> List<T> query(String sql, RowMapper<T> mapper, Object... parameters) throws SQLException {
    try (var statement = connection.prepareStatement(sql)) {
      for (int i = 0; i < parameters.length; i++) statement.setObject(i + 1, parameters[i]);
      try (var rows = statement.executeQuery()) {
        List<T> results = new ArrayList<>();
        while (rows.next()) results.add(mapper.map(rows));
        return results;
      }
    }
  }

  public <T> T one(String sql, RowMapper<T> mapper) throws SQLException {
    return query(sql, mapper).getFirst();
  }

  public synchronized void execute(String sql) throws SQLException {
    try (var statement = connection.createStatement()) {
      statement.execute(sql);
    }
  }

  @Override
  public void close() throws SQLException {
    connection.close();
  }
}
