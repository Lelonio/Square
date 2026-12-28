package android.util;

import java.util.ArrayList;
import java.util.TreeMap;

/** Android's map from int keys, kept in key order as Android keeps it. */
public class SparseIntArray {
    private final TreeMap<Integer, Integer> map = new TreeMap<>();

    public SparseIntArray() {}

    public SparseIntArray(int capacity) {}

    public int get(int key) {
        Integer value = map.get(key);
        return value == null ? 0 : value;
    }

    public int get(int key, int fallback) {
        Integer value = map.get(key);
        return value == null ? fallback : value;
    }

    public void put(int key, int value) {
        map.put(key, value);
    }

    public void append(int key, int value) {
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

    public int valueAt(int index) {
        return new ArrayList<>(map.values()).get(index);
    }

    public int indexOfKey(int key) {
        return map.containsKey(key) ? map.headMap(key).size() : -(map.headMap(key).size() + 1);
    }

    public boolean contentEquals(SparseIntArray other) {
        return other != null && map.equals(other.map);
    }

    public int contentHashCode() {
        return map.hashCode();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof SparseIntArray && map.equals(((SparseIntArray) other).map);
    }

    @Override
    public int hashCode() {
        return map.hashCode();
    }
}
