package atlas.story;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.Arrays;

/** An open-addressing map from long to float without boxing. Zero is reserved and never a valid key. */
final class LongMap {
  interface Visitor {
    void visit(long key, float value);
  }

  private long[] keys;
  private float[] values;
  private int size;

  LongMap(int expected) {
    int capacity = Integer.highestOneBit(Math.max(8, expected * 2 - 1)) << 1;
    keys = new long[capacity];
    values = new float[capacity];
  }

  int size() {
    return size;
  }

  float get(long key) {
    int slot = slot(key);
    return keys[slot] == key ? values[slot] : 0;
  }

  boolean contains(long key) {
    return keys[slot(key)] == key;
  }

  /** Adds to the value under a key, starting from zero, and returns the result. */
  float add(long key, float delta) {
    int slot = slot(key);
    if (keys[slot] != key) {
      if ((size + 1) * 3 > keys.length * 2) {
        LongMap larger = new LongMap(keys.length);
        forEach(larger::add);
        keys = larger.keys;
        values = larger.values;
        slot = slot(key);
      }
      keys[slot] = key;
      size++;
    }
    return values[slot] += delta;
  }

  void forEach(Visitor visitor) {
    for (int i = 0; i < keys.length; i++) if (keys[i] != 0) visitor.visit(keys[i], values[i]);
  }

  /** The {@code n}-th largest value, or the smallest when there are fewer. */
  float cutoff(int n) {
    float[] sorted = new float[size];
    int[] at = {0};
    forEach((key, value) -> sorted[at[0]++] = value);
    Arrays.sort(sorted);
    return size == 0 ? 0 : sorted[Math.max(0, size - n)];
  }

  private int slot(long key) {
    int mask = keys.length - 1;
    int slot = (int) (key ^ (key >>> 32)) & mask;
    while (keys[slot] != 0 && keys[slot] != key) slot = (slot + 1) & mask;
    return slot;
  }

  void write(DataOutput out) throws IOException {
    out.writeInt(size);
    for (int i = 0; i < keys.length; i++) {
      if (keys[i] == 0) continue;
      out.writeLong(keys[i]);
      out.writeFloat(values[i]);
    }
  }

  static LongMap read(DataInput in) throws IOException {
    int size = in.readInt();
    LongMap map = new LongMap(size);
    for (int i = 0; i < size; i++) map.add(in.readLong(), in.readFloat());
    return map;
  }
}
