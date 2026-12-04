package com.krimzik.spectra.api;

import java.util.IdentityHashMap;
import java.util.Objects;
import java.util.function.Consumer;

public final class FrequencyBandIndex<T> {
    private static final class Node<T> {
        final T item;
        final double low;
        final double high;
        final long key;
        Node<T> left;
        Node<T> right;
        int height = 1;
        double maxHigh;

        Node(T item, double low, double high, long key) {
            this.item = item;
            this.low = low;
            this.high = high;
            this.key = key;
            this.maxHigh = high;
        }
    }

    private final IdentityHashMap<T, Node<T>> entries = new IdentityHashMap<>();
    private Node<T> root;
    private long serial;

    public int size() {
        return entries.size();
    }

    public void clear() {
        entries.clear();
        root = null;
    }

    public void put(T item, double low, double high) {
        Objects.requireNonNull(item);
        if (!Double.isFinite(low) || !Double.isFinite(high) || low < 0.0 || high < low) throw new IllegalArgumentException("Invalid frequency interval");
        remove(item);
        Node<T> node = new Node<>(item, low, high, ++serial);
        root = add(root, node);
        entries.put(item, node);
    }

    public void remove(T item) {
        Node<T> old = entries.remove(item);
        if (old != null) root = delete(root, old);
    }

    public void forEachOverlapping(double low, double high, Consumer<? super T> visitor) {
        if (!Double.isFinite(low) || !Double.isFinite(high) || low < 0.0 || high < low) throw new IllegalArgumentException("Invalid frequency query");
        Objects.requireNonNull(visitor);
        visit(root, low, high, visitor);
    }

    private static <T> void visit(Node<T> node, double low, double high, Consumer<? super T> visitor) {
        if (node == null || node.maxHigh < low) return;
        if (node.left != null && node.left.maxHigh >= low) visit(node.left, low, high, visitor);
        if (node.low <= high && node.high >= low) visitor.accept(node.item);
        if (node.low <= high) visit(node.right, low, high, visitor);
    }

    private static <T> int height(Node<T> node) {
        return node == null ? 0 : node.height;
    }

    private static <T> double maximum(Node<T> node) {
        return node == null ? Double.NEGATIVE_INFINITY : node.maxHigh;
    }

    private static <T> Node<T> refresh(Node<T> n) {
        n.height = 1 + Math.max(height(n.left), height(n.right));
        n.maxHigh = Math.max(n.high, Math.max(maximum(n.left), maximum(n.right)));
        return n;
    }

    private static <T> Node<T> rotateLeft(Node<T> n) {
        Node<T> right = n.right;
        n.right = right.left;
        right.left = refresh(n);
        return refresh(right);
    }

    private static <T> Node<T> rotateRight(Node<T> n) {
        Node<T> left = n.left;
        n.left = left.right;
        left.right = refresh(n);
        return refresh(left);
    }

    private static <T> Node<T> balance(Node<T> node) {
        refresh(node);
        int difference = height(node.left) - height(node.right);
        if (difference > 1) {
            if (height(node.left.left) < height(node.left.right)) node.left = rotateLeft(node.left);
            return rotateRight(node);
        }
        if (difference < -1) {
            if (height(node.right.right) < height(node.right.left)) node.right = rotateRight(node.right);
            return rotateLeft(node);
        }

        return node;
    }

    private static <T> int compare(Node<T> a, Node<T> b) {
        int c = Double.compare(a.low, b.low);
        return c != 0 ? c : Long.compare(a.key, b.key);
    }

    private static <T> Node<T> add(Node<T> root, Node<T> inserted) {
        if (root == null) return inserted;
        if (compare(inserted, root) < 0) root.left = add(root.left, inserted);
        else root.right = add(root.right, inserted);
        return balance(root);
    }

    private static <T> Node<T> delete(Node<T> root, Node<T> removed) {
        if (root == null) return null;
        int c = compare(removed, root);
        if (c < 0) root.left = delete(root.left, removed);
        else if (c > 0) root.right = delete(root.right, removed);
        else {
            if (root.left == null) return root.right;
            if (root.right == null) return root.left;
            Node<T> successor = minimum(root.right);
            root.right = deleteMinimum(root.right);
            successor.left = root.left;
            successor.right = root.right;
            root = successor;
        }
        return balance(root);
    }

    private static <T> Node<T> minimum(Node<T> n) {
        while (n.left != null) n = n.left;
        return n;
    }

    private static <T> Node<T> deleteMinimum(Node<T> n) {
        if (n.left == null) return n.right;
        n.left = deleteMinimum(n.left);
        return balance(n);
    }
}