package com.lld.filestorage.drive;

import com.lld.filestorage.access.Role;
import com.lld.filestorage.node.Folder;
import com.lld.filestorage.node.Node;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The folder tree: nodes by id, children, names, paths, inherited access and audiences. Not thread-safe on its
 * own: the drive reads it under the read side of its tree lock and changes it under the write side.
 */
final class Tree {

    private final Map<String, Node> nodes = new HashMap<>();

    void add(Node node) {
        nodes.put(node.id(), node);
        if (!node.isRoot()) {
            folder(node.parentId()).addChild(node.id());
        }
    }

    void remove(Node node) {
        nodes.remove(node.id());
        if (!node.isRoot() && nodes.get(node.parentId()) instanceof Folder parent) {
            parent.removeChild(node.id());
        }
    }

    void reparent(Node node, Folder newParent) {
        folder(node.parentId()).removeChild(node.id());
        node.moveTo(newParent.id());
        newParent.addChild(node.id());
    }

    Node node(String id) {
        return nodes.get(id);
    }

    Folder folder(String id) {
        return (Folder) nodes.get(id);
    }

    Collection<Node> all() {
        return Collections.unmodifiableCollection(nodes.values());
    }

    int size() {
        return nodes.size();
    }

    /** True if the node, or any folder above it, is in the trash. */
    boolean isTrashed(Node node) {
        for (Node current = node; current != null; current = parentOf(current)) {
            if (current.trashedAt() != null) {
                return true;
            }
        }
        return false;
    }

    /** True if {@code node} is the node {@code ancestorId} or anywhere inside it. */
    boolean isWithin(Node node, String ancestorId) {
        for (Node current = node; current != null; current = parentOf(current)) {
            if (current.id().equals(ancestorId)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The strongest role the person has on the node. Owning the node makes them its owner; owning a folder above
     * it gives edit access to what other people put inside; a grant on the node or a folder above gives its role.
     * Access flows down the tree and is only ever added below, never taken away. Edit access is the most anyone
     * but the owner can have, so the walk stops once it finds it.
     */
    Role roleOf(String userId, Node node) {
        if (node.ownerId().equals(userId)) {
            return Role.OWNER;
        }
        Role role = null;
        for (Node current = node; current != null && role != Role.EDITOR; current = parentOf(current)) {
            role = Role.max(role, current.ownerId().equals(userId) ? Role.EDITOR : current.grants().get(userId));
        }
        return role;
    }

    /** Everyone who can open the node: the owners and grantees of it and every folder above; nobody if in the trash. */
    Set<String> audience(Node node) {
        if (isTrashed(node)) {
            return Set.of();
        }
        Set<String> audience = new HashSet<>();
        for (Node current = node; current != null; current = parentOf(current)) {
            audience.add(current.ownerId());
            audience.addAll(current.grants().keySet());
        }
        return audience;
    }

    /** The child outside the trash whose name matches, ignoring case. */
    Optional<Node> childNamed(Folder folder, String name) {
        String key = key(name);
        return folder.children().stream()
                .map(nodes::get)
                .filter(child -> child.trashedAt() == null && key(child.name()).equals(key))
                .findFirst();
    }

    /** {@code wanted} if it is free in the folder, otherwise "name (1).ext", "name (2).ext", and so on. */
    String uniqueName(Folder folder, String wanted) {
        if (childNamed(folder, wanted).isEmpty()) {
            return wanted;
        }
        int dot = wanted.lastIndexOf('.');
        String base = dot > 0 ? wanted.substring(0, dot) : wanted;
        String extension = dot > 0 ? wanted.substring(dot) : "";
        for (int n = 1; ; n++) {
            String candidate = base + " (" + n + ")" + extension;
            if (childNamed(folder, candidate).isEmpty()) {
                return candidate;
            }
        }
    }

    /** The path as the person sees it: from the highest folder they can see down to the node. */
    String path(String userId, Node node) {
        Deque<String> names = new ArrayDeque<>();
        for (Node current = node; current != null && roleOf(userId, current) != null; current = parentOf(current)) {
            names.addFirst(current.name());
        }
        return "/" + String.join("/", names);
    }

    /** The node and everything inside it, parents before children. */
    List<Node> subtree(Node node) {
        List<Node> result = new ArrayList<>();
        Deque<Node> pending = new ArrayDeque<>(List.of(node));
        while (!pending.isEmpty()) {
            Node current = pending.pop();
            result.add(current);
            if (current instanceof Folder folder) {
                folder.children().forEach(id -> pending.push(nodes.get(id)));
            }
        }
        return result;
    }

    private Node parentOf(Node node) {
        return node.isRoot() ? null : nodes.get(node.parentId());
    }

    private static String key(String name) {
        return name.toLowerCase(Locale.ROOT);
    }
}
