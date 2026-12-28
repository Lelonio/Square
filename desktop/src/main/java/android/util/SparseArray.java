package android.util;

import java.util.ArrayList;
import java.util.TreeMap;

/** Android's map from int keys, kept in key order as Android keeps it. */
public class SparseArray<E> {
    private final TreeMap<Integer, E> map = new TreeMap<>();

    public SparseArray() {}

    public SparseArray(int capacity) {}

    public E get(int key) {
        E value = map.get(key);
        return value == null ? null : value;
    }

    public E get(int key, E fallback) {
        E value = map.get(key);
        return value == null ? fallback : value;
    }

    public void put(int key, E value) {
        map.put(key, value);
    }

    public void append(int key, E value) {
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

    public E valueAt(int index) {
        return new ArrayList<>(map.values()).get(index);
    }

    public int indexOfKey(int key) {
        return map.containsKey(key) ? map.headMap(key).size() : -(map.headMap(key).size() + 1);
    }

    public boolean contentEquals(SparseArray<E> other) {
        return other != null && map.equals(other.map);
    }

    public int contentHashCode() {
        return map.hashCode();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof SparseArray && map.equals(((SparseArray<?>) other).map);
    }

    @Override
    public int hashCode() {
        return map.hashCode();
    }
}
