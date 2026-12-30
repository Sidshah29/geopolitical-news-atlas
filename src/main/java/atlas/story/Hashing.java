package atlas.story;

/** 64-bit hashing: FNV-1a over characters, finished with the SplitMix64 mixer. */
public final class Hashing {
  private Hashing() {}

  public static long of(CharSequence text) {
    return of(text, 0, text.length());
  }

  public static long of(CharSequence text, int from, int to) {
    long hash = 0xcbf29ce484222325L;
    for (int i = from; i < to; i++) hash = (hash ^ text.charAt(i)) * 0x100000001b3L;
    return mix(hash);
  }

  public static long mix(long x) {
    x = (x ^ (x >>> 30)) * 0xbf58476d1ce4e5b9L;
    x = (x ^ (x >>> 27)) * 0x94d049bb133111ebL;
    return x ^ (x >>> 31);
  }
}
