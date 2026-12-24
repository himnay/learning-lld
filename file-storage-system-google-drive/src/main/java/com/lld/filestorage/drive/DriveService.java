package com.lld.filestorage.drive;

import com.lld.filestorage.StorageException;
import com.lld.filestorage.access.Role;
import com.lld.filestorage.access.ShareLink;
import com.lld.filestorage.chunk.ChunkHash;
import com.lld.filestorage.chunk.ChunkStore;
import com.lld.filestorage.node.FileNode;
import com.lld.filestorage.node.FileVersion;
import com.lld.filestorage.node.Folder;
import com.lld.filestorage.node.Node;
import com.lld.filestorage.quota.QuotaLedger;
import com.lld.filestorage.sync.ChangeKind;
import com.lld.filestorage.sync.ChangeLog;
import com.lld.filestorage.sync.ChangePage;
import com.lld.filestorage.upload.ChunkRef;
import com.lld.filestorage.upload.UploadPlan;
import com.lld.filestorage.upload.UploadResult;
import com.lld.filestorage.upload.UploadResult.Outcome;

import java.io.ByteArrayOutputStream;
import java.text.Normalizer;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.random.RandomGenerator;

/**
 * Facade of the drive: people, folders and files, uploads, versions, sharing, the trash and the change journal.
 *
 * <p>Metadata (the tree, share links and the journal) is guarded by one read-write lock. Reads and the start of an
 * upload take the read side; every change takes the write side, so a move checks for cycles against a tree nobody
 * else is changing. Chunk bytes never pass under that lock: sending a chunk touches only its upload session and the
 * chunk store, and downloads read chunks after letting go of the lock. Lock order: the tree lock, then an upload
 * session's monitor, then the chunk store or a quota account.
 */
public final class DriveService {

    private static final Comparator<Node> FOLDERS_FIRST_BY_NAME = Comparator
            .comparing((Node node) -> !(node instanceof Folder))
            .thenComparing(node -> node.name().toLowerCase(Locale.ROOT));

    private final DriveSettings settings;
    private final Clock clock;
    private final RandomGenerator random;
    private final ChunkStore chunks;
    private final QuotaLedger quota = new QuotaLedger();
    private final ChangeLog journal = new ChangeLog();
    private final Tree tree = new Tree();
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
    private final Map<String, User> users = new ConcurrentHashMap<>();
    private final Map<String, UploadSession> uploads = new ConcurrentHashMap<>();
    private final Map<String, Set<ChunkHash>> sentBy = new ConcurrentHashMap<>();
    private final Map<String, String> links = new HashMap<>(); // token -> node id, guarded by the tree lock
    private final AtomicLong userIds = new AtomicLong();
    private final AtomicLong nodeIds = new AtomicLong();
    private final AtomicLong sessionIds = new AtomicLong();

    public DriveService(DriveSettings settings, Clock clock, RandomGenerator random) {
        this.settings = settings;
        this.clock = clock;
        this.random = random;
        this.chunks = new ChunkStore(clock, settings.garbageGracePeriod());
    }

    // ------------------------------------------------------------------ people and folders

    /** A new person with an empty "My Drive" folder and a storage limit. */
    public User createUser(String name, long quotaBytes) {
        return write(() -> {
            String userId = "U" + userIds.incrementAndGet();
            quota.open(userId, quotaBytes);
            Folder root = new Folder(nextNodeId(), "My Drive", null, userId);
            tree.add(root);
            User user = new User(userId, name, root.id());
            users.put(userId, user);
            return user;
        });
    }

    public User user(String userId) {
        User user = users.get(userId);
        if (user == null) {
            throw new StorageException("Unknown user " + userId);
        }
        return user;
    }

    public String createFolder(String userId, String parentId, String name) {
        String clean = cleanName(name);
        return write(() -> {
            Folder parent = folder(userId, parentId, Role.EDITOR);
            requireFree(parent, clean, null);
            Folder folder = new Folder(nextNodeId(), clean, parent.id(), userId);
            tree.add(folder);
            record(folder, ChangeKind.ADDED, Set.of(), tree.audience(folder));
            return folder.id();
        });
    }

    // ------------------------------------------------------------------ uploads

    /**
     * Starts saving a new file. The client sends the hash and size of each chunk; the answer lists the chunks it
     * must still send. Only chunks this person has sent before count as already present: a chunk someone else
     * stored must be sent again, so nobody can find out what other people store by watching which chunks are
     * asked for. The size is reserved against the uploader's storage now.
     */
    public UploadPlan startUpload(String userId, String folderId, String name, List<ChunkRef> chunkRefs) {
        String clean = cleanName(name);
        return read(() -> {
            folder(userId, folderId, Role.EDITOR);
            return open(userId, userId, folderId, null, 0, clean, chunkRefs, Set.of());
        });
    }

    /**
     * Starts saving a new version of a file, edited from version {@code baseVersion}. Chunks of the current and
     * base versions need not be sent again: the editor can read them already, so only changed chunks travel. The
     * size is reserved against the file owner's storage. A base so old that it is no longer kept is accepted: the
     * save will become a conflicted copy.
     */
    public UploadPlan startUpdate(String userId, String fileId, int baseVersion, List<ChunkRef> chunkRefs) {
        return read(() -> {
            FileNode file = file(userId, fileId, Role.EDITOR);
            if (baseVersion < 1 || baseVersion > file.current().number()) {
                throw new StorageException("Version " + baseVersion + " not found");
            }
            Set<ChunkHash> readable = new HashSet<>(file.current().chunks());
            file.version(baseVersion).ifPresent(base -> readable.addAll(base.chunks()));
            return open(userId, file.ownerId(), null, fileId, baseVersion, file.name(), chunkRefs, readable);
        });
    }

    /** Sends one chunk of an upload. Sending a chunk twice is harmless. */
    public void uploadChunk(String userId, String sessionId, byte[] content) {
        UploadSession session = session(userId, sessionId);
        ChunkHash hash = ChunkHash.of(content);
        synchronized (session) {
            session.requireOpen(clock.instant());
            if (session.isPinned(hash)) {
                return; // already received, or never needed
            }
            Integer declared = session.declaredSize(hash);
            if (declared == null) {
                throw new StorageException("This chunk is not part of this upload");
            }
            if (declared != content.length) {
                throw new StorageException("Chunk sizes do not match their contents");
            }
            chunks.storeAndPin(content);
            session.received(hash);
        }
        sentBy.computeIfAbsent(userId, id -> ConcurrentHashMap.newKeySet()).add(hash);
    }

    /** What an upload still needs, so a device that lost its connection carries on where it stopped. */
    public UploadPlan resume(String userId, String sessionId) {
        UploadSession session = session(userId, sessionId);
        synchronized (session) {
            session.requireOpen(clock.instant());
            return new UploadPlan(session.id(), session.missing());
        }
    }

    /**
     * Finishes an upload. A new file whose name is taken is saved as "name (1)". A new version whose base is no
     * longer the current version is saved beside the file as a conflicted copy, so neither edit is lost. Content
     * equal to the current version saves nothing. Access is checked again here, not only when the upload started.
     * Committing twice returns the first result.
     */
    public UploadResult commit(String userId, String sessionId) {
        UploadSession session = session(userId, sessionId);
        return write(() -> {
            synchronized (session) {
                if (session.state() == UploadSession.State.COMMITTED) {
                    return session.result();
                }
                session.requireOpen(clock.instant());
                int missing = session.missing().size();
                if (missing > 0) {
                    throw new StorageException(missing == 1 ? "1 chunk is still missing"
                            : missing + " chunks are still missing");
                }
                UploadResult result = session.isUpdate() ? commitVersion(session) : commitNewFile(session);
                session.pinned().forEach(chunks::unpin);
                session.finish(result);
                return result;
            }
        });
    }

    /** Gives up an upload: its reserved storage and its pins go back at once. Cancelling twice is harmless. */
    public void cancelUpload(String userId, String sessionId) {
        UploadSession session = session(userId, sessionId);
        synchronized (session) {
            switch (session.state()) {
                case OPEN -> abandon(session, UploadSession.State.CANCELLED);
                case COMMITTED -> throw new StorageException("This upload is already finished");
                case EXPIRED, CANCELLED -> {
                }
            }
        }
    }

    /** Ends uploads past their lifetime, giving back their reserved storage and pins; returns how many. */
    public int expireUploads() {
        Instant now = clock.instant();
        int expired = 0;
        for (UploadSession session : uploads.values()) {
            synchronized (session) {
                if (now.isBefore(session.expiresAt())) {
                    continue;
                }
                if (session.state() == UploadSession.State.OPEN) {
                    abandon(session, UploadSession.State.EXPIRED);
                    expired++;
                }
                uploads.remove(session.id(), session);
            }
        }
        return expired;
    }

    // ------------------------------------------------------------------ reading

    public byte[] download(String userId, String fileId) {
        List<ChunkHash> parts = read(() -> file(userId, fileId, Role.VIEWER).current().chunks());
        return assemble(parts);
    }

    public byte[] download(String userId, String fileId, int versionNumber) {
        List<ChunkHash> parts = read(() -> file(userId, fileId, Role.VIEWER).version(versionNumber)
                .orElseThrow(() -> new StorageException("Version " + versionNumber + " not found")).chunks());
        return assemble(parts);
    }

    /** The folder's items outside the trash: folders first, then by name. */
    public List<Entry> list(String userId, String folderId) {
        return read(() -> folder(userId, folderId, Role.VIEWER).children().stream()
                .map(tree::node)
                .filter(child -> child.trashedAt() == null)
                .sorted(FOLDERS_FIRST_BY_NAME)
                .map(child -> entry(userId, child))
                .toList());
    }

    /** Items shared with this person directly, outside the trash. */
    public List<Entry> sharedWithMe(String userId) {
        user(userId);
        return read(() -> tree.all().stream()
                .filter(node -> node.grants().containsKey(userId) && !tree.isTrashed(node))
                .sorted(FOLDERS_FIRST_BY_NAME)
                .map(node -> entry(userId, node))
                .toList());
    }

    /** The items this person owns and put in the trash. */
    public List<Entry> trashOf(String userId) {
        user(userId);
        return read(() -> tree.all().stream()
                .filter(node -> node.trashedAt() != null && node.ownerId().equals(userId))
                .sorted(FOLDERS_FIRST_BY_NAME)
                .map(node -> entry(userId, node))
                .toList());
    }

    /**
     * Every file this person owns and pays for, largest first, wherever it is: in the trash, or in a folder they
     * can no longer open. Nobody pays for storage they cannot find.
     */
    public List<StorageItem> storageOf(String userId) {
        user(userId);
        return read(() -> tree.all().stream()
                .<FileNode>mapMulti((node, files) -> {
                    if (node instanceof FileNode file && file.ownerId().equals(userId)) {
                        files.accept(file);
                    }
                })
                .map(file -> new StorageItem(file.id(), file.name(), file.storedBytes(), file.versions().size(),
                        tree.isTrashed(file)))
                .sorted(Comparator.comparingLong(StorageItem::bytes).reversed().thenComparing(StorageItem::name))
                .toList());
    }

    public String path(String userId, String nodeId) {
        return read(() -> tree.path(userId, node(userId, nodeId, Role.VIEWER)));
    }

    public List<FileVersion> versions(String userId, String fileId) {
        return read(() -> file(userId, fileId, Role.VIEWER).versions());
    }

    public Optional<Role> roleOf(String userId, String nodeId) {
        return read(() -> {
            Node node = tree.node(nodeId);
            return Optional.ofNullable(node == null || tree.isTrashed(node) ? null : tree.roleOf(userId, node));
        });
    }

    /** Everyone who can open the item, with their role, strongest first; access inherited from folders included. */
    public Map<String, Role> whoHasAccess(String userId, String nodeId) {
        return read(() -> {
            Node node = node(userId, nodeId, Role.VIEWER);
            Map<String, Role> access = new LinkedHashMap<>();
            tree.audience(node).stream()
                    .sorted(Comparator.comparing((String id) -> tree.roleOf(id, node)).reversed()
                            .thenComparing(Comparator.naturalOrder()))
                    .forEach(id -> access.put(id, tree.roleOf(id, node)));
            return access;
        });
    }

    // ------------------------------------------------------------------ changing the tree

    public void rename(String userId, String nodeId, String newName) {
        String clean = cleanName(newName);
        write(() -> {
            Node node = node(userId, nodeId, Role.EDITOR);
            requireNotRoot(node);
            requireFree(tree.folder(node.parentId()), clean, node);
            node.rename(clean);
            Set<String> audience = tree.audience(node);
            record(node, ChangeKind.RENAMED, audience, audience);
        });
    }

    /**
     * Moves an item into another folder. Access inherited from the old folder goes and the new folder's comes. The
     * owner keeps paying for the item, and can always find it in their storage view.
     */
    public void move(String userId, String nodeId, String newParentId) {
        write(() -> {
            Node node = node(userId, nodeId, Role.EDITOR);
            requireNotRoot(node);
            Folder target = folder(userId, newParentId, Role.EDITOR);
            if (tree.isWithin(target, node.id())) {
                throw new StorageException("You cannot move a folder into itself or one of its subfolders");
            }
            if (target.id().equals(node.parentId())) {
                return;
            }
            requireFree(target, node.name(), node);
            Set<String> before = tree.audience(node);
            tree.reparent(node, target);
            record(node, ChangeKind.MOVED, before, tree.audience(node));
        });
    }

    /** Copies a file's current version. No bytes are copied: the copy points at the same chunks. */
    public String copy(String userId, String fileId, String folderId) {
        return write(() -> {
            FileNode file = file(userId, fileId, Role.VIEWER);
            Folder folder = folder(userId, folderId, Role.EDITOR);
            FileVersion current = file.current();
            if (!quota.charge(userId, current.size())) {
                throw storageFull("Your", userId, current.size());
            }
            FileVersion first = new FileVersion(1, current.chunks(), current.size(), userId, clock.instant());
            reference(first);
            FileNode copy = new FileNode(nextNodeId(), tree.uniqueName(folder, "Copy of " + file.name()), folder.id(),
                    userId, first);
            tree.add(copy);
            record(copy, ChangeKind.ADDED, Set.of(), tree.audience(copy));
            return copy.id();
        });
    }

    // ------------------------------------------------------------------ trash

    /**
     * Puts an item, and everything inside it, in its owner's trash. Only the owner can. Items inside that other
     * people own go back to their own "My Drive" first: nobody's files vanish because someone else tidied up.
     */
    public void moveToTrash(String userId, String nodeId) {
        write(() -> {
            Node node = node(userId, nodeId, Role.VIEWER);
            requireNotRoot(node);
            if (!node.ownerId().equals(userId)) {
                throw new StorageException("Only the owner can move this to the trash");
            }
            if (node instanceof Folder folder) {
                sendOthersHome(folder, userId);
            }
            Map<Node, Set<String>> before = new LinkedHashMap<>();
            announcedWith(node).forEach(item -> before.put(item, tree.audience(item)));
            node.trash(clock.instant());
            before.forEach((item, audience) -> record(item, ChangeKind.TRASHED, audience, Set.of()));
        });
    }

    /**
     * Takes an item out of the trash, back to its folder; to "My Drive" if that folder is in the trash too or its
     * owner can no longer open it. A name taken meanwhile gets a number.
     */
    public void restore(String userId, String nodeId) {
        write(() -> {
            Node node = tree.node(nodeId);
            if (node == null || node.trashedAt() == null || !node.ownerId().equals(userId)) {
                throw new StorageException("Item not found in your trash");
            }
            Folder parent = tree.folder(node.parentId());
            if (tree.isTrashed(parent) || tree.roleOf(userId, parent) == null) {
                parent = tree.folder(user(userId).rootFolderId());
                tree.reparent(node, parent);
            }
            node.rename(tree.uniqueName(parent, node.name()));
            node.untrash();
            announcedWith(node).forEach(item -> record(item, ChangeKind.RESTORED, Set.of(), tree.audience(item)));
        });
    }

    /** Deletes for good everything in this person's trash; returns how many items were in it. */
    public int emptyTrash(String userId) {
        user(userId);
        return write(() -> purgeWhere(node -> node.ownerId().equals(userId)));
    }

    /** Deletes for good the items that have been in the trash for the trash lifetime; returns how many. */
    public int purgeExpiredTrash() {
        Instant cutoff = clock.instant().minus(settings.trashLifetime());
        return write(() -> purgeWhere(node -> !node.trashedAt().isAfter(cutoff)));
    }

    // ------------------------------------------------------------------ versions

    /** Makes an old version current again, as a new version. No bytes are copied. */
    public UploadResult restoreVersion(String userId, String fileId, int versionNumber) {
        return write(() -> {
            FileNode file = file(userId, fileId, Role.EDITOR);
            FileVersion old = file.version(versionNumber)
                    .orElseThrow(() -> new StorageException("Version " + versionNumber + " not found"));
            if (file.current().sameContentAs(old.chunks())) {
                return new UploadResult(file.id(), file.name(), file.current().number(), Outcome.UNCHANGED);
            }
            if (!quota.charge(file.ownerId(), old.size())) {
                throw storageFull(file.ownerId().equals(userId) ? "Your" : "The owner's", file.ownerId(), old.size());
            }
            FileVersion restored = new FileVersion(file.nextVersionNumber(), old.chunks(), old.size(), userId,
                    clock.instant());
            addVersion(file, restored);
            return new UploadResult(file.id(), file.name(), restored.number(), Outcome.NEW_VERSION);
        });
    }

    // ------------------------------------------------------------------ sharing

    /** Gives a person view or edit access to an item and everything inside it. Editors and owners can share. */
    public void share(String userId, String nodeId, String granteeId, Role role) {
        user(granteeId);
        if (role == Role.OWNER) {
            throw new StorageException("To give ownership, offer it to them");
        }
        write(() -> {
            Node node = node(userId, nodeId, Role.EDITOR);
            requireNotRoot(node);
            if (node.ownerId().equals(granteeId)) {
                throw new StorageException("The owner already has full access");
            }
            Set<String> before = tree.audience(node);
            node.grant(granteeId, role);
            record(node, ChangeKind.SHARED, before, tree.audience(node));
        });
    }

    /**
     * Removes a direct grant, and with it any offer of ownership to that person. Access inherited from a folder above
     * stays until it is removed there. Editors can remove anyone's grant, and anyone can remove their own.
     */
    public void unshare(String userId, String nodeId, String granteeId) {
        write(() -> {
            Node node = node(userId, nodeId, userId.equals(granteeId) ? Role.VIEWER : Role.EDITOR);
            if (!node.grants().containsKey(granteeId)) {
                return;
            }
            Set<String> before = tree.audience(node);
            node.revoke(granteeId);
            record(node, ChangeKind.UNSHARED, before, tree.audience(node));
        });
    }

    /** A new link to the item; an older link to it stops working. */
    public ShareLink createLink(String userId, String nodeId, Role role) {
        if (role == Role.OWNER) {
            throw new StorageException("A link can give view or edit access only");
        }
        return write(() -> {
            Node node = node(userId, nodeId, Role.EDITOR);
            requireNotRoot(node);
            if (node.link() != null) {
                links.remove(node.link().token());
            }
            byte[] secret = new byte[16];
            random.nextBytes(secret);
            ShareLink link = new ShareLink(Base64.getUrlEncoder().withoutPadding().encodeToString(secret), role);
            node.setLink(link);
            links.put(link.token(), node.id());
            return link;
        });
    }

    /** Stops the item's link from working. People who already joined with it keep their grants until removed. */
    public void removeLink(String userId, String nodeId) {
        write(() -> {
            Node node = node(userId, nodeId, Role.EDITOR);
            if (node.link() != null) {
                links.remove(node.link().token());
                node.setLink(null);
            }
        });
    }

    /**
     * A signed-in person opens a link: they get its role on the item as a direct grant, listed with everyone
     * else's, unless they already have that much access. Never lowers anyone's access.
     */
    public Entry joinWithLink(String userId, String token) {
        user(userId);
        return write(() -> {
            Node node = token == null ? null : tree.node(links.get(token));
            if (node == null || tree.isTrashed(node)) {
                throw new StorageException("Item not found");
            }
            Role role = tree.roleOf(userId, node);
            if (role == null || !role.atLeast(node.link().role())) {
                Set<String> before = tree.audience(node);
                node.grant(userId, Role.max(node.grants().get(userId), node.link().role()));
                record(node, ChangeKind.SHARED, before, tree.audience(node));
            }
            return entry(userId, node);
        });
    }

    /** Downloads a file through a link to it or to a folder above it, without signing in. */
    public byte[] downloadWithLink(String token, String fileId) {
        List<ChunkHash> parts = read(() -> {
            String linkedId = token == null ? null : links.get(token);
            Node node = tree.node(fileId);
            if (linkedId == null || !(node instanceof FileNode file) || !tree.isWithin(file, linkedId)
                    || tree.isTrashed(file)) {
                throw new StorageException("Item not found");
            }
            return file.current().chunks();
        });
        return assemble(parts);
    }

    /**
     * Offers ownership of an item to someone who can already open it. Nothing changes until they accept, so
     * nobody's storage fills up with files they never agreed to take.
     */
    public void offerOwnership(String userId, String nodeId, String candidateId) {
        user(candidateId);
        write(() -> {
            Node node = node(userId, nodeId, Role.VIEWER);
            requireNotRoot(node);
            if (!node.ownerId().equals(userId)) {
                throw new StorageException("Only the owner can do this");
            }
            if (candidateId.equals(userId)) {
                throw new StorageException("You already own this");
            }
            if (tree.roleOf(candidateId, node) == null) {
                throw new StorageException("Share this item with them first");
            }
            node.offerOwnership(candidateId);
        });
    }

    /**
     * Accepts an offer of ownership. The item's storage moves to the new owner, who must have room for it; the
     * previous owner keeps edit access.
     */
    public void acceptOwnership(String userId, String nodeId) {
        write(() -> {
            Node node = node(userId, nodeId, Role.VIEWER);
            if (!userId.equals(node.pendingOwnerId())) {
                throw new StorageException("You have not been offered this item");
            }
            long bytes = node instanceof FileNode file ? file.storedBytes() : 0;
            if (!quota.charge(userId, bytes)) {
                throw storageFull("Your", userId, bytes);
            }
            String previous = node.ownerId();
            quota.credit(previous, bytes);
            Set<String> before = tree.audience(node);
            node.changeOwner(userId);
            node.revoke(userId);
            node.grant(previous, Role.EDITOR);
            record(node, ChangeKind.SHARED, before, tree.audience(node));
        });
    }

    // ------------------------------------------------------------------ sync, storage and checks

    /** Changes after {@code cursor} that this person's devices need, at most {@code limit} of them. */
    public ChangePage changes(String userId, long cursor, int limit) {
        user(userId);
        return read(() -> journal.since(userId, cursor, limit));
    }

    public long latestCursor() {
        return read(journal::latest);
    }

    public QuotaLedger.Usage usage(String userId) {
        user(userId);
        return quota.usage(userId);
    }

    public ChunkStore.Stats storageStats() {
        return chunks.stats();
    }

    /** Deletes chunks unused for the grace period; returns how many. */
    public int collectGarbage() {
        return chunks.collectGarbage();
    }

    /**
     * A consistency check, like the scrubbers that verify real storage: an empty list means the tree, the quotas
     * and the chunk counts agree. Run it when no chunk is being sent, or pin counts may be caught mid-change.
     */
    public List<String> check() {
        return write(() -> {
            List<String> problems = new ArrayList<>();
            Map<String, Long> ownedBytes = new HashMap<>();
            Map<ChunkHash, Integer> references = new HashMap<>();
            for (Node node : tree.all()) {
                checkPlace(node, problems);
                if (node instanceof FileNode file) {
                    ownedBytes.merge(file.ownerId(), file.storedBytes(), Long::sum);
                    file.versions().forEach(version -> version.chunks()
                            .forEach(hash -> references.merge(hash, 1, Integer::sum)));
                }
                if (node.trashedAt() != null && tree.subtree(node).stream()
                        .anyMatch(inside -> !inside.ownerId().equals(node.ownerId()))) {
                    problems.add(node.id() + " is in the trash with someone else's items inside");
                }
                if (node.link() != null && !node.id().equals(links.get(node.link().token()))) {
                    problems.add(node.id() + " has a link the drive does not know");
                }
            }
            if (links.values().stream().anyMatch(id -> tree.node(id) == null)) {
                problems.add("A link points at a deleted item");
            }
            Map<String, Long> reserved = new HashMap<>();
            Map<ChunkHash, Integer> pins = new HashMap<>();
            for (UploadSession session : uploads.values()) {
                synchronized (session) {
                    if (session.state() == UploadSession.State.OPEN) {
                        reserved.merge(session.payerId(), session.size(), Long::sum);
                        session.pinned().forEach(hash -> pins.merge(hash, 1, Integer::sum));
                    }
                }
            }
            for (User user : users.values()) {
                if (!(tree.node(user.rootFolderId()) instanceof Folder root && root.isRoot()
                        && root.ownerId().equals(user.id()))) {
                    problems.add(user.name() + " has no My Drive");
                }
                QuotaLedger.Usage usage = quota.usage(user.id());
                long owned = ownedBytes.getOrDefault(user.id(), 0L);
                if (usage.used() != owned) {
                    problems.add(user.name() + " is charged " + usage.used() + " bytes but owns " + owned);
                }
                long held = reserved.getOrDefault(user.id(), 0L);
                if (usage.reserved() != held) {
                    problems.add(user.name() + " has " + usage.reserved() + " bytes reserved but open uploads hold "
                            + held);
                }
            }
            Set<ChunkHash> hashes = new LinkedHashSet<>(chunks.hashes());
            hashes.addAll(references.keySet());
            hashes.addAll(pins.keySet());
            for (ChunkHash hash : hashes) {
                int expectedReferences = references.getOrDefault(hash, 0);
                int expectedPins = pins.getOrDefault(hash, 0);
                if (!chunks.contains(hash)) {
                    problems.add("Chunk " + hash + " is in use but missing");
                } else if (chunks.references(hash) != expectedReferences || chunks.pins(hash) != expectedPins) {
                    problems.add("Chunk " + hash + " counts " + chunks.references(hash) + " references and "
                            + chunks.pins(hash) + " pins, expected " + expectedReferences + " and " + expectedPins);
                }
            }
            return problems;
        });
    }

    // ------------------------------------------------------------------ helpers

    private UploadPlan open(String userId, String payerId, String folderId, String fileId, int baseVersion,
                            String name, List<ChunkRef> chunkRefs, Set<ChunkHash> readable) {
        long size = sizeOf(chunkRefs);
        if (!quota.reserve(payerId, size)) {
            throw storageFull(payerId.equals(userId) ? "Your" : "The owner's", payerId, size);
        }
        Set<ChunkHash> known = new HashSet<>(readable);
        known.addAll(sentBy.getOrDefault(userId, Set.of()));
        Set<ChunkHash> pinned = new LinkedHashSet<>();
        Set<ChunkHash> missing = new LinkedHashSet<>();
        try {
            for (ChunkRef ref : chunkRefs) {
                if (pinned.contains(ref.hash()) || missing.contains(ref.hash())) {
                    continue;
                }
                if (known.contains(ref.hash()) && chunks.pin(ref.hash())) {
                    pinned.add(ref.hash());
                    if (chunks.sizeOf(ref.hash()) != ref.size()) {
                        throw new StorageException("Chunk sizes do not match their contents");
                    }
                } else {
                    missing.add(ref.hash());
                }
            }
        } catch (RuntimeException e) {
            pinned.forEach(chunks::unpin);
            quota.release(payerId, size);
            throw e;
        }
        UploadSession session = new UploadSession("S" + sessionIds.incrementAndGet(), userId, payerId, folderId, fileId,
                baseVersion, name, chunkRefs, size, pinned, missing, clock.instant().plus(settings.uploadLifetime()));
        uploads.put(session.id(), session);
        return new UploadPlan(session.id(), List.copyOf(missing));
    }

    private long sizeOf(List<ChunkRef> chunkRefs) {
        Map<ChunkHash, Integer> sizes = new HashMap<>();
        long size = 0;
        for (ChunkRef ref : chunkRefs) {
            if (ref.size() > settings.maxChunkSize()) {
                throw new StorageException("A chunk can have at most " + settings.maxChunkSize() + " bytes");
            }
            Integer earlier = sizes.putIfAbsent(ref.hash(), ref.size());
            if (earlier != null && earlier != ref.size()) {
                throw new StorageException("Chunk sizes do not match their contents");
            }
            size += ref.size();
        }
        return size;
    }

    private UploadResult commitNewFile(UploadSession session) {
        Folder folder = folder(session.userId(), session.folderId(), Role.EDITOR);
        FileVersion first = new FileVersion(1, session.hashes(), session.size(), session.userId(), clock.instant());
        String name = tree.uniqueName(folder, session.name());
        payFor(session, session.userId());
        reference(first);
        FileNode file = new FileNode(nextNodeId(), name, folder.id(), session.userId(), first);
        tree.add(file);
        record(file, ChangeKind.ADDED, Set.of(), tree.audience(file));
        return new UploadResult(file.id(), name, 1, Outcome.CREATED);
    }

    private UploadResult commitVersion(UploadSession session) {
        FileNode file = file(session.userId(), session.fileId(), Role.EDITOR);
        List<ChunkHash> content = session.hashes();
        Instant now = clock.instant();
        if (file.current().sameContentAs(content)) {
            quota.release(session.payerId(), session.size());
            return new UploadResult(file.id(), file.name(), file.current().number(), Outcome.UNCHANGED);
        }
        if (file.current().number() != session.baseVersion()) {
            Folder folder = tree.folder(file.parentId());
            String name = tree.uniqueName(folder, conflictedName(file.name(), user(session.userId()).name(), now));
            FileVersion first = new FileVersion(1, content, session.size(), session.userId(), now);
            payFor(session, file.ownerId());
            reference(first);
            FileNode copy = new FileNode(nextNodeId(), name, folder.id(), file.ownerId(), first);
            file.grants().forEach(copy::grant); // whoever could open the file can open the copy beside it
            tree.add(copy);
            record(copy, ChangeKind.ADDED, Set.of(), tree.audience(copy));
            return new UploadResult(copy.id(), name, 1, Outcome.CONFLICTED_COPY);
        }
        FileVersion version = new FileVersion(file.nextVersionNumber(), content, session.size(), session.userId(), now);
        payFor(session, file.ownerId());
        addVersion(file, version);
        return new UploadResult(file.id(), file.name(), version.number(), Outcome.NEW_VERSION);
    }

    /** Turns the upload's reservation into use by {@code owner}, who may have changed since the upload began. */
    private void payFor(UploadSession session, String owner) {
        if (owner.equals(session.payerId())) {
            quota.settle(owner, session.size(), session.size());
            return;
        }
        if (!quota.charge(owner, session.size())) {
            throw storageFull("The owner's", owner, session.size());
        }
        quota.release(session.payerId(), session.size());
    }

    private void addVersion(FileNode file, FileVersion version) {
        reference(version);
        file.addVersion(version);
        for (FileVersion old : file.pruneTo(settings.keepVersions())) {
            dereference(old);
            quota.credit(file.ownerId(), old.size());
        }
        Set<String> audience = tree.audience(file);
        record(file, ChangeKind.MODIFIED, audience, audience);
    }

    /** Moves the items inside {@code folder} that someone other than {@code ownerId} owns to their own "My Drive". */
    private void sendOthersHome(Folder folder, String ownerId) {
        for (String childId : List.copyOf(folder.children())) {
            Node child = tree.node(childId);
            if (!child.ownerId().equals(ownerId)) {
                Folder home = tree.folder(user(child.ownerId()).rootFolderId());
                Set<String> before = tree.audience(child);
                child.rename(tree.uniqueName(home, child.name()));
                tree.reparent(child, home);
                record(child, ChangeKind.MOVED, before, tree.audience(child));
            } else if (child instanceof Folder inner) {
                sendOthersHome(inner, ownerId);
            }
        }
    }

    /**
     * The items to journal when {@code node} goes to the trash or comes back: the node, and everything inside it with
     * grants of its own, because those people may not know the folder above.
     */
    private List<Node> announcedWith(Node node) {
        return tree.subtree(node).stream().filter(item -> item == node || !item.grants().isEmpty()).toList();
    }

    private int purgeWhere(Predicate<Node> test) {
        List<Node> trashed = tree.all().stream().filter(node -> node.trashedAt() != null && test.test(node)).toList();
        for (Node node : trashed) {
            if (tree.node(node.id()) != null) { // not already deleted with a folder above it
                purge(node);
            }
        }
        return trashed.size();
    }

    /** Deletes a trashed item and everything inside it. Only its owner's items are inside: see moveToTrash. */
    private void purge(Node node) {
        for (Node gone : tree.subtree(node)) {
            if (gone instanceof FileNode file) {
                file.versions().forEach(this::dereference);
                quota.credit(file.ownerId(), file.storedBytes());
            }
            if (gone.link() != null) {
                links.remove(gone.link().token());
            }
            tree.remove(gone);
            record(gone, ChangeKind.DELETED, Set.of(gone.ownerId()), Set.of());
        }
    }

    private void abandon(UploadSession session, UploadSession.State end) {
        session.pinned().forEach(chunks::unpin);
        quota.release(session.payerId(), session.size());
        session.end(end);
    }

    private void reference(FileVersion version) {
        version.chunks().forEach(chunks::addReference);
    }

    private void dereference(FileVersion version) {
        version.chunks().forEach(chunks::removeReference);
    }

    private byte[] assemble(List<ChunkHash> parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        parts.forEach(hash -> out.writeBytes(chunks.read(hash)));
        return out.toByteArray();
    }

    /**
     * The node, if the person has at least {@code needed} on it and it is not in the trash. An item the person
     * cannot see at all is "not found", exactly like one that does not exist, so its existence is not revealed.
     */
    private Node node(String userId, String nodeId, Role needed) {
        user(userId);
        Node node = tree.node(nodeId);
        Role role = node == null ? null : tree.roleOf(userId, node);
        if (role == null) {
            throw new StorageException("Item not found");
        }
        if (tree.isTrashed(node)) {
            throw new StorageException("This item is in the trash; restore it first");
        }
        if (!role.atLeast(needed)) {
            throw new StorageException("You need edit access to do this");
        }
        return node;
    }

    private Folder folder(String userId, String folderId, Role needed) {
        if (!(node(userId, folderId, needed) instanceof Folder folder)) {
            throw new StorageException("Only folders can contain items");
        }
        return folder;
    }

    private FileNode file(String userId, String fileId, Role needed) {
        if (!(node(userId, fileId, needed) instanceof FileNode file)) {
            throw new StorageException("This is a folder, not a file");
        }
        return file;
    }

    private UploadSession session(String userId, String sessionId) {
        UploadSession session = uploads.get(sessionId);
        if (session == null || !session.userId().equals(userId)) {
            throw new StorageException("Upload not found");
        }
        return session;
    }

    private Entry entry(String userId, Node node) {
        Role role = tree.roleOf(userId, node);
        return switch (node) {
            case FileNode file -> new Entry(file.id(), file.name(), false, file.current().size(),
                    file.current().number(), file.ownerId(), role);
            case Folder folder -> new Entry(folder.id(), folder.name(), true, 0, 0, folder.ownerId(), role);
        };
    }

    private void checkPlace(Node node, List<String> problems) {
        if (!node.isRoot() && !(tree.node(node.parentId()) instanceof Folder parent
                && parent.children().contains(node.id()))) {
            problems.add(node.id() + " is not listed by its folder");
        }
        Node current = node;
        for (int steps = 0; current != null && !current.isRoot(); steps++) {
            if (steps > tree.size()) {
                problems.add(node.id() + " is in a cycle");
                return;
            }
            current = tree.node(current.parentId());
        }
        if (current == null) {
            problems.add(node.id() + " does not lead up to a My Drive");
        }
        if (node instanceof Folder folder) {
            Set<String> names = new HashSet<>();
            for (String childId : folder.children()) {
                Node child = tree.node(childId);
                if (child == null || !folder.id().equals(child.parentId())) {
                    problems.add(folder.id() + " lists " + childId + ", which is not inside it");
                } else if (child.trashedAt() == null && !names.add(child.name().toLowerCase(Locale.ROOT))) {
                    problems.add("Two items in " + folder.id() + " are named " + child.name());
                }
            }
        }
    }

    private void requireFree(Folder folder, String name, Node except) {
        Optional<Node> clash = tree.childNamed(folder, name);
        if (clash.isPresent() && clash.get() != except) {
            throw new StorageException("A file or folder named " + name + " already exists here");
        }
    }

    private static void requireNotRoot(Node node) {
        if (node.isRoot()) {
            throw new StorageException("My Drive itself cannot be changed or shared");
        }
    }

    /** Names are stored in Unicode NFC, so "é" typed as one character or as "e" plus an accent is the same name. */
    private String cleanName(String name) {
        if (name == null || name.isBlank()) {
            throw new StorageException("A name cannot be empty");
        }
        String clean = Normalizer.normalize(name, Normalizer.Form.NFC);
        if (clean.contains("/")) {
            throw new StorageException("A name cannot contain '/'");
        }
        if (clean.equals(".") || clean.equals("..")) {
            throw new StorageException("A name cannot be '.' or '..'");
        }
        if (clean.length() > settings.maxNameLength()) {
            throw new StorageException("A name can have at most " + settings.maxNameLength() + " characters");
        }
        return clean;
    }

    private static String conflictedName(String name, String userName, Instant now) {
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String extension = dot > 0 ? name.substring(dot) : "";
        return base + " (conflicted copy " + LocalDate.ofInstant(now, ZoneOffset.UTC) + " " + userName + ")" + extension;
    }

    private StorageException storageFull(String whose, String payerId, long bytes) {
        return new StorageException(whose + " storage is full: this needs " + bytes + " bytes and "
                + Math.max(0, quota.usage(payerId).free()) + " are free");
    }

    private void record(Node node, ChangeKind kind, Set<String> before, Set<String> after) {
        journal.append(node.id(), kind, clock.instant(), before, after);
    }

    private String nextNodeId() {
        return "N" + nodeIds.incrementAndGet();
    }

    private <T> T read(Supplier<T> action) {
        lock.readLock().lock();
        try {
            return action.get();
        } finally {
            lock.readLock().unlock();
        }
    }

    private <T> T write(Supplier<T> action) {
        lock.writeLock().lock();
        try {
            return action.get();
        } finally {
            lock.writeLock().unlock();
        }
    }

    private void write(Runnable action) {
        write(() -> {
            action.run();
            return null;
        });
    }
}
