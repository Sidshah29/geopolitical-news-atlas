package atlas.feed;

import java.util.Map;

/** Decodes the HTML character references GDELT leaves in headlines; most non-Latin ones arrive as nothing else. */
final class Entities {
  private static final Map<String, String> NAMED =
      Map.ofEntries(
          Map.entry("amp", "&"), Map.entry("lt", "<"), Map.entry("gt", ">"), Map.entry("quot", "\""),
          Map.entry("apos", "'"), Map.entry("nbsp", " "), Map.entry("ndash", "\u2013"), Map.entry("mdash", "\u2014"),
          Map.entry("lsquo", "\u2018"), Map.entry("rsquo", "\u2019"), Map.entry("ldquo", "\u201c"),
          Map.entry("rdquo", "\u201d"), Map.entry("hellip", "\u2026"));

  private Entities() {}

  static String decode(String text) {
    // Some publishers escape twice: &amp;#8217; needs a second pass.
    String once = pass(text);
    return once.indexOf('&') >= 0 ? pass(once) : once;
  }

  private static String pass(String text) {
    int amp = text.indexOf('&');
    if (amp < 0) return text;
    StringBuilder out = new StringBuilder(text.length());
    int from = 0;
    for (; amp >= 0; amp = text.indexOf('&', from)) {
      int end = text.indexOf(';', amp);
      String decoded = end > amp && end - amp <= 10 ? reference(text.substring(amp + 1, end)) : null;
      out.append(text, from, amp).append(decoded == null ? "&" : decoded);
      from = decoded == null ? amp + 1 : end + 1;
    }
    return out.append(text, from, text.length()).toString();
  }

  private static String reference(String name) {
    if (!name.startsWith("#")) return NAMED.get(name);
    try {
      boolean hex = name.length() > 1 && (name.charAt(1) | 32) == 'x';
      int code = hex ? Integer.parseInt(name, 2, name.length(), 16) : Integer.parseInt(name, 1, name.length(), 10);
      return Character.isValidCodePoint(code) ? Character.toString(code) : null;
    } catch (NumberFormatException notAReference) {
      return null;
    }
  }
}
