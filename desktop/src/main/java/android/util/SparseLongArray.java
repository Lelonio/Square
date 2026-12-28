package android.util;

import java.util.ArrayList;
import java.util.TreeMap;

/** Android's map from int keys, kept in key order as Android keeps it. */
public class SparseLongArray {
    private final TreeMap<Integer, Long> map = new TreeMap<>();

    public SparseLongArray() {}

    public SparseLongArray(int capacity) {}

    public long get(int key) {
        Long value = map.get(key);
        return value == null ? 0L : value;
    }

    public long get(int key, long fallback) {
        Long value = map.get(key);
        return value == null ? fallback : value;
    }

    public void put(int key, long value) {
        map.put(key, value);
    }

    public void append(int key, long value) {
        map.put(key, value);
    }

    public void delete(int key) {
        map.remove(key);
    }

    public void remove(int key) {
        map.remove(key);
    }

    public void clear() {
        map.clear();
    }

    public int size() {
        return map.size();
    }

    public int keyAt(int index) {
        return new ArrayList<>(map.keySet()).get(index);
    }

    public long valueAt(int index) {
        return new ArrayList<>(map.values()).get(index);
    }

    public int indexOfKey(int key) {
        return map.containsKey(key) ? map.headMap(key).size() : -(map.headMap(key).size() + 1);
    }

    public boolean contentEquals(SparseLongArray other) {
        return other != null && map.equals(other.map);
    }

    public int contentHashCode() {
        return map.hashCode();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof SparseLongArray && map.equals(((SparseLongArray) other).map);
    }

    @Override
    public int hashCode() {
        return map.hashCode();
    }
}
