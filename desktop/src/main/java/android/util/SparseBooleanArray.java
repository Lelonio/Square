package android.util;

import java.util.ArrayList;
import java.util.TreeMap;

/** Android's map from int keys, kept in key order as Android keeps it. */
public class SparseBooleanArray {
    private final TreeMap<Integer, Boolean> map = new TreeMap<>();

    public SparseBooleanArray() {}

    public SparseBooleanArray(int capacity) {}

    public boolean get(int key) {
        Boolean value = map.get(key);
        return value == null ? false : value;
    }

    public boolean get(int key, boolean fallback) {
        Boolean value = map.get(key);
        return value == null ? fallback : value;
    }

    public void put(int key, boolean value) {
        map.put(key, value);
    }

    public void append(int key, boolean value) {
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

    public boolean valueAt(int index) {
        return new ArrayList<>(map.values()).get(index);
    }

    public int indexOfKey(int key) {
        return map.containsKey(key) ? map.headMap(key).size() : -(map.headMap(key).size() + 1);
    }

    public boolean contentEquals(SparseBooleanArray other) {
        return other != null && map.equals(other.map);
    }

    public int contentHashCode() {
        return map.hashCode();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof SparseBooleanArray && map.equals(((SparseBooleanArray) other).map);
    }

    @Override
    public int hashCode() {
        return map.hashCode();
    }
}
