package com.lld.filestorage.node;

import com.lld.filestorage.access.Role;
import com.lld.filestorage.access.ShareLink;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A file or folder in the tree (the composite pattern). Mutable, and changed only by the drive while it holds
 * its tree lock. A node in the trash keeps its place; everything inside a trashed folder is hidden with it.
 */
public sealed abstract class Node permits Folder, FileNode {

    private final String id;
    private final Map<String, Role> grants = new LinkedHashMap<>();
    private String name;
    private String parentId;
    private String ownerId;
    private Instant trashedAt;
    private ShareLink link;
    private String pendingOwnerId;

    protected Node(String id, String name, String parentId, String ownerId) {
        this.id = id;
        this.name = name;
        this.parentId = parentId;
        this.ownerId = ownerId;
    }

    public String id() {
        return id;
    }

    public String name() {
        return name;
    }

    /** Null for a user's root folder. */
    public String parentId() {
        return parentId;
    }

    public String ownerId() {
        return ownerId;
    }

    /** When the node itself was put in the trash; null if it was not (it may still be inside a trashed folder). */
    public Instant trashedAt() {
        return trashedAt;
    }

    public Map<String, Role> grants() {
        return Collections.unmodifiableMap(grants);
    }

    public ShareLink link() {
        return link;
    }

    /** Who has been offered ownership and has not accepted yet; null if nobody. */
    public String pendingOwnerId() {
        return pendingOwnerId;
    }

    public boolean isRoot() {
        return parentId == null;
    }

    public void rename(String newName) {
        name = newName;
    }

    public void moveTo(String newParentId) {
        parentId = newParentId;
    }

    public void changeOwner(String newOwnerId) {
        ownerId = newOwnerId;
        pendingOwnerId = null;
    }

    public void offerOwnership(String candidateId) {
        pendingOwnerId = candidateId;
    }

    public void trash(Instant now) {
        trashedAt = now;
    }

    public void untrash() {
        trashedAt = null;
    }

    public void grant(String userId, Role role) {
        grants.put(userId, role);
    }

    /** Takes back the person's grant, and any offer of ownership made to them. */
    public void revoke(String userId) {
        grants.remove(userId);
        if (userId.equals(pendingOwnerId)) {
            pendingOwnerId = null;
        }
    }

    public void setLink(ShareLink newLink) {
        link = newLink;
    }
}
