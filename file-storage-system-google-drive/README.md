# File Storage System (Google Drive)

> Design a Drive-style file store. Files are split into content-addressed chunks, and each chunk is stored once however many people upload it. Uploads send only missing chunks without revealing what other people store. Versions and conflicted copies keep every offline edit. Folders pass sharing down the tree, with links and an ownership transfer the new owner must accept. The trash never deletes other people's files. Storage limits hold even when uploads run at the same time, and devices sync from a change journal.

Storing a file sounds like writing bytes under a name. The hard parts are elsewhere:
- **Big files and bad networks.** A 2 GB video must survive a dropped connection, and should not be sent again if the drive already has it.
- **Deduplication without leaks.** The same bytes get uploaded by many people, but the drive must not reveal who stores what.
- **Edits that shift bytes.** Inserting one byte at the start of a file shifts every fixed-size block after it.
- **Offline edits on two devices.** Both must survive.
- **Folders that carry access.** Moving one folder changes who can see thousands of files.
- **Mixed ownership.** A shared folder holds files owned by different people, so trashing it must not delete someone else's work.
- **Storage accounting.** Limits must count every version, still be fair when chunks are shared, and hold when twenty uploads start at once.
- **Garbage collection.** It must never delete a chunk that an upload was just told it need not send, or that a download is still reading.

This module models all of it in memory:
- SHA-256 chunk addresses, content-defined chunking and per-person known chunks.
- Reference counts with pins and a grace period, and storage reserved when an upload starts.
- Versions with conflicted copies.
- A folder tree under one read-write lock, with inherited roles.
- Links that add listed grants, and two-step ownership transfer.
- A trash that sends other people's items home.
- A change journal that records who could see each change, before and after.
- A consistency checker.

---

## Table of Contents

1. [Problem Statement](#1-problem-statement)
2. [Clarifying Questions](#2-clarifying-questions)
3. [Requirements](#3-requirements)
4. [Use Case Diagram](#4-use-case-diagram)
5. [Core Entities](#5-core-entities)
6. [Class Diagram](#6-class-diagram)
7. [Sequence Diagram: Uploading Only What Is Missing](#7-sequence-diagram-uploading-only-what-is-missing)
8. [Sequence Diagram: Two Devices Edit the Same File](#8-sequence-diagram-two-devices-edit-the-same-file)
9. [Sequence Diagram: A Device Catches Up from Its Cursor](#9-sequence-diagram-a-device-catches-up-from-its-cursor)
10. [State Machine Diagrams](#10-state-machine-diagrams)
11. [Activity Diagram: Committing an Upload](#11-activity-diagram-committing-an-upload)
12. [Chunks, Deduplication and Storage in Detail](#12-chunks-deduplication-and-storage-in-detail)
13. [Sharing, Access and the Trash in Detail](#13-sharing-access-and-the-trash-in-detail)
14. [Data Flow Diagram: Metadata, Chunks, Storage and the Journal](#14-data-flow-diagram-metadata-chunks-storage-and-the-journal)
15. [Design Patterns, Principles and Best Practices](#15-design-patterns-principles-and-best-practices)
16. [Concurrency and Thread Safety](#16-concurrency-and-thread-safety)
17. [Edge Cases and Cross-Questions](#17-edge-cases-and-cross-questions)
18. [Scaling to Production](#18-scaling-to-production)
19. [Design Decisions and Trade-offs](#19-design-decisions-and-trade-offs)
20. [Interview Q&A](#20-interview-qa)
    - [Q1. Why split files into chunks at all?](#q1-why-split-files-into-chunks-at-all)
    - [Q2. Why content-defined chunking, and how does the gear hash choose boundaries?](#q2-why-content-defined-chunking-and-how-does-the-gear-hash-choose-boundaries)
    - [Q3. Why address chunks by SHA-256? What about collisions?](#q3-why-address-chunks-by-sha-256-what-about-collisions)
    - [Q4. Two people upload the same file. Why does the second one still have to send it?](#q4-two-people-upload-the-same-file-why-does-the-second-one-still-have-to-send-it)
    - [Q5. How do you know when a chunk can be deleted?](#q5-how-do-you-know-when-a-chunk-can-be-deleted)
    - [Q6. Why pins and a grace period on top of reference counts?](#q6-why-pins-and-a-grace-period-on-top-of-reference-counts)
    - [Q7. How is storage charged when chunks are shared?](#q7-how-is-storage-charged-when-chunks-are-shared)
    - [Q8. Walk through uploading a 2 GB video on a bad connection.](#q8-walk-through-uploading-a-2-gb-video-on-a-bad-connection)
    - [Q9. Twenty uploads start at once on a nearly full drive. How do you stop them overfilling it?](#q9-twenty-uploads-start-at-once-on-a-nearly-full-drive-how-do-you-stop-them-overfilling-it)
    - [Q10. The commit request times out and the client retries. What happens?](#q10-the-commit-request-times-out-and-the-client-retries-what-happens)
    - [Q11. The uploader loses access, or the folder is trashed, during the upload. What happens?](#q11-the-uploader-loses-access-or-the-folder-is-trashed-during-the-upload-what-happens)
    - [Q12. Two devices edit the same file offline. What happens when both come online?](#q12-two-devices-edit-the-same-file-offline-what-happens-when-both-come-online)
    - [Q13. Why not last writer wins, or an automatic merge?](#q13-why-not-last-writer-wins-or-an-automatic-merge)
    - [Q14. How does restoring an old version work, and why does it copy no bytes?](#q14-how-does-restoring-an-old-version-work-and-why-does-it-copy-no-bytes)
    - [Q15. How do you check whether someone can open a file deep inside a shared folder?](#q15-how-do-you-check-whether-someone-can-open-a-file-deep-inside-a-shared-folder)
    - [Q16. Why does someone without access get "Item not found" instead of "Access denied"?](#q16-why-does-someone-without-access-get-item-not-found-instead-of-access-denied)
    - [Q17. How do you stop two moves from creating a cycle?](#q17-how-do-you-stop-two-moves-from-creating-a-cycle)
    - [Q18. Why are names unique per folder, and how are they compared?](#q18-why-are-names-unique-per-folder-and-how-are-they-compared)
    - [Q19. How do share links work, and how are they revoked?](#q19-how-do-share-links-work-and-how-are-they-revoked)
    - [Q20. Why does ownership transfer need the new owner to accept?](#q20-why-does-ownership-transfer-need-the-new-owner-to-accept)
    - [Q21. Alice trashes a shared folder that contains Bob's file. What happens to Bob's file?](#q21-alice-trashes-a-shared-folder-that-contains-bobs-file-what-happens-to-bobs-file)
    - [Q22. How does restore decide where the item goes?](#q22-how-does-restore-decide-where-the-item-goes)
    - [Q23. How does a device keep its local copy in sync?](#q23-how-does-a-device-keep-its-local-copy-in-sync)
    - [Q24. How would you scale this to billions of files?](#q24-how-would-you-scale-this-to-billions-of-files)
    - [Q25. How do you detect corruption or counting drift?](#q25-how-do-you-detect-corruption-or-counting-drift)
    - [Q26. How would you add end-to-end encryption, or real-time collaboration?](#q26-how-would-you-add-end-to-end-encryption-or-real-time-collaboration)
21. [Complexity](#21-complexity)
22. [Interview Plan (60-90 min)](#22-interview-plan-60-90-min)
23. [Project Structure and How to Run](#23-project-structure-and-how-to-run)

---

## 1. Problem Statement

Each person has a "My Drive" folder tree and a storage limit.
- **Uploads.** Devices upload files in chunks, resume broken uploads and save new versions. Two devices editing the same file must not lose either edit.
- **Sharing.** People share files and folders with others as viewers or editors, or by link, and access flows down the tree.
- **Trash.** An item stays in the trash for 30 days before it is deleted for good.
- **Storage.** The limit covers every kept version of every file the person owns.
- **Sync.** Devices keep a local copy up to date by asking for the changes since their last cursor.
- **Deduplication.** The drive stores each distinct chunk once, and never lets anyone learn what others store.

## 2. Clarifying Questions

| Question | Assumption |
|---|---|
| How is a file stored? | As a list of chunk hashes (its manifest), one list per version. Chunks are at most 4 MiB (configurable). The demo uses content-defined chunks of 2 to 32 KiB. |
| Who cuts the chunks? | The client, with fixed-size or content-defined (gear hash) chunking. The server sees hashes, sizes and bytes, and checks that they agree. |
| Deduplicate across people? | Storage: yes, one copy of each distinct chunk for everybody. Bandwidth: a client skips only chunks that person sent before, or chunks of the file being edited. |
| Who owns a file? | Whoever uploaded it, as in a personal Drive, and the owner pays for it. Ownership moves only when someone accepts an offer. |
| Which roles? | Viewer, editor and owner. Grants add up going down the tree and never take access away. Owning a folder gives edit access, not ownership, to items other people put in it. |
| Same name twice in a folder? | No: names are unique per folder, ignoring case, after Unicode NFC. Uploads, restores and copies are numbered, as in "name (1)". Creating, renaming and moving refuse a taken name. |
| How many versions? | 100 per file (configurable), oldest pruned first. Every kept version counts against the owner's storage. |
| Two devices edit the same file? | Each save names the version it was edited from. If another save came first, this one becomes "name (conflicted copy date person)" beside the file. |
| Trash? | Only the owner can trash an item, and trashing a folder hides everything inside it. Items inside that other people own go back to their owners' My Drive first. Items are deleted for good after 30 days, or when the trash is emptied. |
| What counts against storage? | Every kept version at its full (logical) size, trash included, even when the chunks are shared. A copy is charged to whoever copies it. |
| Sync? | A journal of changes, each recording who could see the item before and after. Devices page through it from a cursor. |
| Out of scope | Search, previews, real-time co-editing, organisation-owned shared drives, encryption keys, byte-range streaming. Discussed in the Q&A. |

## 3. Requirements

**Functional**
- People and folders: create a person with a My Drive and a limit; create folders.
- Uploads:
  - start with chunk hashes and sizes; the answer lists the chunks to send;
  - send chunks in any order (sending one twice is harmless);
  - resume after a broken connection;
  - commit, which gives a new file, a new version, a conflicted copy or "unchanged";
  - cancel; an upload expires after 24 hours.
- Reading:
  - download any kept version;
  - list a folder; see a path and the versions;
  - see what is shared with me, my trash, my storage, and who has access.
- Organising: rename; move (no cycles, unique names); copy (no bytes copied).
- Versions: restore an old version as a new one.
- Sharing:
  - share and unshare (editors); leave a share (anyone);
  - links: create, replace, remove; download without signing in; join to get a listed grant;
  - offer and accept ownership.
- Trash: trash (owner only), restore, empty, automatic purge after 30 days.
- Sync: the changes since a cursor, in pages, each marked "show" or "remove".
- Maintenance: expire uploads, collect unused chunks after a grace period, check consistency.

**Non-functional**
- **No byte is lost or served damaged.** Chunks are checked against their hash on every read. A commit is all or nothing, and a half-uploaded file is never visible.
- **No edit is lost.** A save from an old version becomes a conflicted copy.
- **Storage limits hold under concurrency.** Uploads reserve their size when they start.
- **A chunk is deleted only when it is truly unused.** No kept version may reference it, no open upload may pin it, and it must have stayed unused for the whole grace period.
- **No information leaks.**
  - An item a person cannot open looks exactly like one that does not exist.
  - Deduplication never reveals other people's files.
- **The tree never gets a cycle**, whatever moves run at the same time.
- **The consistency check agrees** on the tree, storage used and reserved, reference and pin counts, and links.

## 4. Use Case Diagram

```mermaid
flowchart LR
    owner(["Owner"])
    collaborator(["Collaborator: editor or viewer"])
    holder(["Anyone with a link"])
    device(["Sync client on a device"])
    jobs(["Maintenance jobs"])
    subgraph drive ["File Storage System"]
        upload(["Upload, resume or cancel a file"])
        save(["Save a new version"])
        browse(["Download, list, see versions and paths"])
        organise(["Create folders, rename, move, copy"])
        share(["Share, unshare, leave"])
        links(["Create, replace or remove a link"])
        linkuse(["Download or join through a link"])
        own(["Offer or accept ownership"])
        trash(["Trash, restore, empty the trash"])
        oldversion(["Restore an old version"])
        storage(["See storage used and what uses it"])
        sync(["Pull the changes since a cursor"])
        sweep(["Expire uploads, purge old trash, collect garbage, check consistency"])
    end
    owner --> upload
    owner --> save
    owner --> browse
    owner --> organise
    owner --> share
    owner --> links
    owner --> own
    owner --> trash
    owner --> oldversion
    owner --> storage
    collaborator --> upload
    collaborator --> save
    collaborator --> browse
    collaborator --> organise
    collaborator --> share
    collaborator --> own
    holder --> linkuse
    device --> sync
    device --> upload
    jobs --> sweep
```

## 5. Core Entities

| Entity | Responsibility |
|---|---|
| `DriveService` | Facade: people, folders, uploads, downloads, versions, sharing, links, ownership, trash, sync, maintenance and the consistency check. Holds the tree lock. |
| `DriveClient` | The device's half of the upload protocol: chunk the file, send the hashes, send only what is missing, commit. Counts the bytes it sent. |
| `Chunker`: `FixedSizeChunker`, `ContentDefinedChunker` | Split content into chunks; the content-defined one uses a gear rolling hash. |
| `ChunkHash` | A chunk's address: the SHA-256 of its bytes. |
| `ChunkStore` | Content-addressed bytes, each stored once, with reference and pin counts and grace-period garbage collection. Bytes are checked against their hash on every read. |
| `Node` (sealed): `Folder`, `FileNode` | A tree node (the composite pattern): name, folder, owner, grants, link, trash time, pending owner. A file keeps its versions. |
| `FileVersion` | One version's manifest: its chunk hashes, size, author and time. |
| `Tree` | Nodes by id, inherited roles, audiences, unique names, paths, subtrees. Guarded by the drive's lock. |
| `UploadSession` | An upload in progress: declared chunks, missing and pinned chunks, the payer, the base version, its state. |
| `QuotaLedger` | Per person: limit, bytes used, bytes reserved by uploads in progress. |
| `ChangeLog`, `Change`, `ChangeView`, `ChangePage`, `ChangeKind` | The append-only journal with each change's audience before and after; pages of it for one person. |
| `Role`, `ShareLink` | Viewer, editor, owner; a link's random token and role. |
| `UploadPlan`, `UploadResult`, `ChunkRef` | The chunks to send for a session; the result of a commit; a chunk's hash and size. |
| `Entry`, `StorageItem`, `User`, `DriveSettings`, `StorageException` | A listing row with the caller's role; a file someone pays for; a person and their root; the limits; errors written for people. |

## 6. Class Diagram

```mermaid
classDiagram
    direction LR
    class DriveService {
        -Tree tree
        -ChunkStore chunks
        -QuotaLedger quota
        -ChangeLog journal
        -ReentrantReadWriteLock lock
        -Map~String,UploadSession~ uploads
        -Map~String,Set~ sentBy
        -Map~String,String~ links
        +createUser(name, quotaBytes) User
        +createFolder(userId, parentId, name) String
        +startUpload(userId, folderId, name, chunkRefs) UploadPlan
        +startUpdate(userId, fileId, baseVersion, chunkRefs) UploadPlan
        +uploadChunk(userId, sessionId, bytes)
        +resume(userId, sessionId) UploadPlan
        +commit(userId, sessionId) UploadResult
        +cancelUpload(userId, sessionId)
        +download(userId, fileId) bytes
        +list(userId, folderId) List~Entry~
        +move(userId, nodeId, newParentId)
        +copy(userId, fileId, folderId) String
        +share(userId, nodeId, granteeId, role)
        +createLink(userId, nodeId, role) ShareLink
        +joinWithLink(userId, token) Entry
        +offerOwnership(userId, nodeId, candidateId)
        +acceptOwnership(userId, nodeId)
        +moveToTrash(userId, nodeId)
        +restore(userId, nodeId)
        +purgeExpiredTrash() int
        +restoreVersion(userId, fileId, number) UploadResult
        +changes(userId, cursor, limit) ChangePage
        +storageOf(userId) List~StorageItem~
        +check() List~String~
    }
    class DriveClient {
        -Chunker chunker
        -AtomicLong bytesSent
        +upload(folderId, name, content) UploadResult
        +update(fileId, baseVersion, content) UploadResult
    }
    class Chunker {
        <<interface>>
        +split(content) List
    }
    class FixedSizeChunker
    class ContentDefinedChunker {
        -long[] GEAR
        -int minSize
        -int maxSize
        -long mask
    }
    class ChunkStore {
        -Map~ChunkHash,Stored~ chunks
        +storeAndPin(bytes) ChunkHash
        +pin(hash) boolean
        +unpin(hash)
        +addReference(hash)
        +removeReference(hash)
        +read(hash) bytes
        +collectGarbage() int
    }
    class ChunkHash {
        <<record>>
        +String hex
        +of(bytes) ChunkHash
    }
    class Tree {
        -Map~String,Node~ nodes
        +roleOf(userId, node) Role
        +audience(node) Set
        +isTrashed(node) boolean
        +isWithin(node, ancestorId) boolean
        +uniqueName(folder, wanted) String
        +path(userId, node) String
    }
    class Node {
        <<sealed>>
        -String id
        -String name
        -String parentId
        -String ownerId
        -Map~String,Role~ grants
        -Instant trashedAt
        -ShareLink link
        -String pendingOwnerId
    }
    class Folder {
        -Set~String~ children
    }
    class FileNode {
        -List~FileVersion~ versions
        +current() FileVersion
        +pruneTo(keep) List
        +storedBytes() long
    }
    class FileVersion {
        <<record>>
        +int number
        +List~ChunkHash~ chunks
        +long size
        +String authorId
    }
    class UploadSession {
        -String payerId
        -int baseVersion
        -Set~ChunkHash~ pinned
        -Set~ChunkHash~ missing
        -State state
    }
    class QuotaLedger {
        +reserve(userId, bytes) boolean
        +settle(userId, reserved, used)
        +release(userId, reserved)
        +charge(userId, bytes) boolean
        +credit(userId, bytes)
    }
    class ChangeLog {
        -ConcurrentSkipListMap~Long,Change~ changes
        +append(nodeId, kind, at, before, after) Change
        +since(userId, cursor, limit) ChangePage
    }
    class Change {
        <<record>>
        +long sequence
        +ChangeKind kind
        +Set audienceBefore
        +Set audienceAfter
    }
    class Role {
        <<enumeration>>
        VIEWER
        EDITOR
        OWNER
    }
    DriveClient --> DriveService
    DriveClient --> Chunker
    Chunker <|.. FixedSizeChunker
    Chunker <|.. ContentDefinedChunker
    DriveService *-- Tree
    DriveService *-- ChunkStore
    DriveService *-- QuotaLedger
    DriveService *-- ChangeLog
    DriveService *-- UploadSession
    Tree o-- Node
    Node <|-- Folder
    Node <|-- FileNode
    FileNode *-- FileVersion
    FileVersion --> ChunkHash
    ChunkStore --> ChunkHash
    ChangeLog *-- Change
    Node --> Role
```

## 7. Sequence Diagram: Uploading Only What Is Missing

```mermaid
sequenceDiagram
    autonumber
    participant C as Laptop (DriveClient)
    participant D as DriveService
    participant Q as QuotaLedger
    participant S as ChunkStore
    C->>C: split into chunks, SHA-256 of each
    C->>D: startUpload(folder, "holiday.mov", hashes and sizes)
    Note over D: read lock, edit access to the folder?
    D->>Q: reserve(Alice, 300,000 bytes)
    Q-->>D: reserved, used + reserved stays within the limit
    loop each distinct chunk
        D->>S: pin(hash) if Alice sent it before or can already read it
        S-->>D: pinned, or not stored
    end
    D-->>C: plan with session S7 and the chunks not pinned
    loop each missing chunk
        C->>D: uploadChunk(S7, bytes)
        Note over D: session monitor only, declared hash and same size?
        D->>S: storeAndPin(bytes), kept once even if Bob stored it already
    end
    Note over C: the connection drops, then comes back
    C->>D: resume(S7)
    D-->>C: the chunks still missing
    C->>D: uploadChunk(S7, the rest)
    C->>D: commit(S7)
    Note over D: write lock, edit access checked again, name made unique
    D->>Q: settle(reserved 300,000, used 300,000)
    D->>S: addReference for each chunk of version 1, then unpin
    D->>D: add the file to the tree, journal ADDED for everyone who can see it
    D-->>C: CREATED holiday.mov, version 1
```

## 8. Sequence Diagram: Two Devices Edit the Same File

```mermaid
sequenceDiagram
    autonumber
    participant A as Alice's laptop
    participant B as Bob's phone
    participant D as DriveService
    Note over A,B: both downloaded plan.txt at version 1
    A->>D: startUpdate(plan, base 1, chunk list)
    D-->>A: only the changed chunks are missing
    A->>D: uploadChunk, then commit
    Note over D: the current version 1 is the base
    D-->>A: NEW_VERSION 2, charged to the owner
    B->>D: startUpdate(plan, base 1, chunk list)
    B->>D: uploadChunk, then commit
    Note over D: the current version is 2, the base is 1, and the content differs
    D->>D: save "plan (conflicted copy 2026-11-27 Bob).txt" beside it, owned by the file's owner, with the file's grants
    D-->>B: CONFLICTED_COPY
    B->>D: another save from base 1 whose content equals version 2
    D-->>B: UNCHANGED, nothing saved, the reservation goes back
```

## 9. Sequence Diagram: A Device Catches Up from Its Cursor

```mermaid
sequenceDiagram
    autonumber
    participant A as Alice
    participant D as DriveService
    participant J as ChangeLog
    participant C as Carol's laptop
    A->>D: share(Team, Carol, VIEWER)
    D->>J: SHARED Team, audience before Alice and Bob, after Alice, Bob and Carol
    A->>D: commit a new version of Team/Drafts/plan.txt
    D->>J: MODIFIED plan.txt, the audience includes Carol through Team
    A->>D: move(brief.txt, My Drive)
    D->>J: MOVED brief.txt, Carol only in the audience before
    C->>D: changes(Carol, cursor 12, limit 50)
    D->>J: entries after 12 with Carol before or after
    J-->>D: 13 SHARED, 14 MODIFIED, 15 ADDED, 16 MOVED
    D-->>C: the page with a visible flag on each entry, cursor 16, no more
    C->>D: list(Team), new to this device
    C->>D: download(plan.txt), which changed
    Note over C: brief.txt is no longer visible, so the device deletes its copy
```

## 10. State Machine Diagrams

### Upload session

```mermaid
stateDiagram-v2
    [*] --> OPEN: startUpload or startUpdate (size reserved, known chunks pinned)
    OPEN --> OPEN: uploadChunk, resume
    OPEN --> COMMITTED: commit (every chunk present, access checked again)
    OPEN --> CANCELLED: cancelUpload (pins and reservation released)
    OPEN --> EXPIRED: 24 hours old, expireUploads (pins and reservation released)
    COMMITTED --> [*]: forgotten after its lifetime
    CANCELLED --> [*]: forgotten after its lifetime
    EXPIRED --> [*]: forgotten
```

A retried commit returns the first result until the session is forgotten. Sending a chunk, resuming or committing after the end gives a clear reason: "This upload is already finished", "This upload was cancelled" or "This upload has expired; please start again". A commit refused because access was lost or the folder went to the trash leaves the session open: the client can cancel, or retry after a restore.

### An item

```mermaid
stateDiagram-v2
    [*] --> Active: created or uploaded
    Active --> Active: rename, move, share, new version
    Active --> Trashed: moveToTrash by the owner (other people's items inside go home first)
    Active --> Hidden: a folder above it is trashed
    Hidden --> Active: that folder is restored
    Hidden --> Deleted: that folder is deleted for good
    Trashed --> Active: restore (to its folder, or to My Drive)
    Trashed --> Deleted: emptyTrash, or 30 days in the trash
    Deleted --> [*]: references dropped, storage credited, links removed
```

### A chunk

```mermaid
stateDiagram-v2
    [*] --> InUse: stored by an upload, pinned
    InUse --> InUse: pins and references come and go
    InUse --> Unused: last pin and last reference gone
    Unused --> InUse: pinned by a new upload
    Unused --> Collected: unused for the whole grace period, collectGarbage
    Collected --> [*]
```

A chunk is "in use" while any kept version references it or any open upload pins it. The grace period restarts every time it becomes unused.

## 11. Activity Diagram: Committing an Upload

```mermaid
flowchart TD
    start([commit session]) --> done{Already committed?}
    done -->|yes| first([Return the first result])
    done -->|no| open{Open and not expired?}
    open -->|no| ended([Refuse: cancelled or expired])
    open -->|yes| all{Every chunk received?}
    all -->|no| waiting(["Refuse: N chunks are still missing"])
    all -->|yes| kind{New file or new version?}
    kind -->|new file| access1{Edit access to the folder now, and not in the trash?}
    access1 -->|no| stays([Refuse, the session stays open])
    access1 -->|yes| name["Take the name, or 'name (1)' if it is taken"]
    name --> settle[The reservation becomes use]
    settle --> refs[Add a reference to each chunk]
    refs --> add[Add the file, journal ADDED]
    add --> created([Unpin, CREATED])
    kind -->|new version| access2{Edit access to the file now?}
    access2 -->|no| stays
    access2 -->|yes| same{Same chunks as the current version?}
    same -->|yes| unchanged([Release the reservation, UNCHANGED])
    same -->|no| base{Is the base still the current version?}
    base -->|no| copy["Conflicted copy beside the file, owned by its owner, with its grants"]
    copy --> pay1[Charge the owner as of now, who may have changed]
    pay1 --> conflicted([Unpin, CONFLICTED_COPY])
    base -->|yes| pay2[Charge the owner]
    pay2 --> version[Add the version, prune past the limit, credit what was pruned]
    version --> modified[Journal MODIFIED]
    modified --> newversion([Unpin, NEW_VERSION])
```

## 12. Chunks, Deduplication and Storage in Detail

### A file is a list of chunk hashes

A version (`FileVersion`) holds no bytes. It is the ordered list of its chunks' SHA-256 hashes (the manifest), plus its size, author and time.
- Two versions that share most chunks share most storage.
- A copy, or a restored version, is a new list pointing at the same chunks, so it costs no bytes.
- Every chunk is checked against its hash when read (`ChunkStore.read`), so a damaged chunk is reported instead of served.

### Fixed-size versus content-defined chunks

**Fixed-size chunking** cuts every N bytes. It is simple, but one byte inserted near the start shifts every later boundary. Every later chunk changes, and the whole tail must be sent again.

**Content-defined chunking** (`ContentDefinedChunker`) cuts where the content says so:
- It runs a gear hash: `hash = (hash << 1) + GEAR[byte]`.
- It cuts after a byte where the low bits of the hash are all zero (`hash & (average - 1) == 0`), within a minimum and a maximum size.
- Each shift pushes older bytes out of the low bits. With an 8 KiB average, the low 13 bits depend only on the last 13 bytes.
- So a boundary depends on the content just before it, not on its offset in the file. After an insertion, the boundaries after the edit fall in the same places, and those chunks deduplicate.

In the demo, inserting 53 bytes near the start of a 120,000-byte file:
- keeps 0 of 15 fixed 8 KiB chunks;
- keeps 12 of 13 content-defined chunks;
- makes the save send 14,003 bytes instead of 120,053.

Sizes and the gear table:
- After the minimum, a cut happens with probability 1/8192 per byte. Chunks therefore average about min + average: 2 KiB + 8 KiB, so about 10 KiB (30 chunks for 300,000 random bytes in the demo).
- The gear table is fixed by a seed, because every client must cut in the same places.
- FastCDC goes further. It makes cuts harder before the average size and easier after it, which narrows the spread of sizes. It also spreads the mask bits over the whole hash, which widens the window that decides a cut. This solution keeps the basic form.

### Who sends what

The upload plan asks for every chunk except:
- those this person has sent before, from any device (`sentBy`);
- for a new version, those in the file's current and base versions, which the editor can read anyway.

A chunk someone else stored must be sent again, although storage still keeps one copy. Suppose instead the drive skipped every chunk it already had:
- The plan would answer "does anyone store this exact chunk?" for any hash.
- An attacker could confirm a guess about someone's file, for example a known letter where only the salary varies.
- Anyone holding a hash could claim the file without having the bytes.

Early cross-user deduplication in a popular sync service had both problems. Researchers showed it could confirm whether a file existed, and a tool called Dropship used hash-only uploads to fetch other people's files.

Per-person bandwidth deduplication closes both holes. It costs bandwidth for popular files, but storage deduplication still saves the bytes.

### Reference counts, pins and the grace period

A chunk counts:
- **references:** one per use in a kept version;
- **pins:** one per open upload that relies on it.

A plan pins every chunk it tells the client not to send, so garbage collection cannot delete it between "you need not send this" and the commit. A chunk with no references and no pins is not deleted at once. It waits a grace period (24 hours) from the moment it became unused, and any new pin restarts the wait.

The grace period also protects downloads. A download reads the chunk list under the read lock, and the bytes after releasing it. If the file is deleted for good in between, its chunks are still there.

### Storage limits

`QuotaLedger` keeps, per person:
- **limit;**
- **used:** the full size of every kept version of every file they own, in the trash or not;
- **reserved:** the sizes of their uploads in progress.

How each operation is charged:
- **Starting an upload** reserves its full size, and fails if `used + reserved + size > limit`. Uploads started together therefore can never add up to more than the limit.
- **Commit** turns the reservation into use. **Cancel and expiry** give it back.
- **A new version** is reserved against the file's owner, who pays for every version, including an editor's. If ownership changed during the upload, commit charges the new owner and releases the old reservation.
- **A copy** is charged to whoever copies. **A conflicted copy** is charged to the file's owner.
- **Pruning and purging** credit the bytes back.

Charges use full sizes even when chunks are shared. What you pay does not depend on what strangers store; the savings from deduplication are the provider's.

### Versions

- Each save adds a version. The oldest versions beyond `keepVersions` (100) are pruned, and their bytes credited.
- A save whose chunks equal the current version saves nothing (`UNCHANGED`).
- A save from an older base becomes a conflicted copy. So does a save from a base already pruned, rather than an error: an offline laptop can come back after more than 100 saves.
- Restoring version n adds a new version with n's chunk list. No bytes are copied, and the history stays linear.

## 13. Sharing, Access and the Trash in Detail

### Roles flow down the tree

`Tree.roleOf(person, node)` works like this:
- The node's owner is `OWNER`.
- Anyone else gets the strongest of what they find walking up from the node to its root:
  - a grant on the node or on any folder above it;
  - `EDITOR` for owning a folder above it. You can edit what others put in your folder, but not delete it or give it away.

Access is only ever added going down. A grant below never takes away access given above, and unsharing removes only a direct grant. Each check costs O(depth).

### No access looks like no item

If a person cannot open an item at all, they get "Item not found", the same message as for an id that does not exist. A "permission denied" would confirm that the id exists. Two other messages apply only to items the person can see:
- without the role needed: "You need edit access to do this";
- in the trash: "This item is in the trash; restore it first".

### Links

`createLink` makes a 128-bit random token: 22 characters of URL-safe base64.
- **Without signing in,** anyone holding the token can download the linked file, or any file in the linked folder. `downloadWithLink` checks that the file is inside the link's item and not in the trash.
- **Signed in,** a person who opens the link with `joinWithLink` gets the link's role as a direct grant. The grant shows in "who has access" and can be removed like any other. A link never lowers anyone's access.
- **A new link** replaces the old token.
- **Removing the link** stops anonymous downloads and new joins. People who already joined keep their listed grants.

### Ownership needs an acceptance

The owner offers ownership to someone who can already open the item, and nothing changes until they accept. On acceptance:
- the item's bytes (all kept versions) move from the old owner's storage to the new owner's, who must have room;
- the previous owner keeps edit access through a grant;
- a newer offer replaces an older one.

Without the acceptance step, anyone could fill a stranger's storage by "giving" them large files. Consumer Drive also asks the new owner to accept.

### The trash

**Trashing.**
- Only the owner can trash an item.
- Trashing a folder hides everything inside it: `isTrashed` checks the node and every folder above it.
- First, items inside that other people own move to their own My Drive (`sendOthersHome`), numbered if the name is taken there. Nobody's files disappear because someone else tidied up.
- A trashed subtree therefore holds only its owner's items, which `check()` verifies.

**Restoring.**
- An item goes back to its folder.
- It goes to the owner's My Drive instead if that folder is also in the trash, or the owner can no longer open it.
- It is numbered if its name was taken meanwhile.

**Deleting for good** happens on `emptyTrash`, or 30 days after an item was trashed (`purgeExpiredTrash`):
- references are dropped and storage is credited;
- links are removed;
- a `DELETED` change goes to the owner's devices.

### Names

- Names are normalised to Unicode NFC. "é" typed as one character, or as "e" plus a combining accent (common from macOS), is the same name.
- Within a folder, names are unique ignoring case (`toLowerCase(Locale.ROOT)`), among items not in the trash.
- Uploads, restores, copies, conflicted copies and items sent home get "name (1).ext" when the name is taken, because a sync client cannot stop to ask.
- Creating a folder, renaming and moving are interactive, so they refuse: "A file or folder named X already exists here".
- A name cannot be empty, contain '/', be '.' or '..', or run past 255 characters.

## 14. Data Flow Diagram: Metadata, Chunks, Storage and the Journal

```mermaid
flowchart LR
    device(["Device app"])
    collaborator(["Collaborator"])
    holder(["Anyone with a link"])
    jobs(["Maintenance jobs"])
    subgraph system ["File Storage System"]
        P1(("1 Start upload"))
        P2(("2 Receive chunks"))
        P3(("3 Commit"))
        P4(("4 Download"))
        P5(("5 Organise and share"))
        P6(("6 Trash and purge"))
        P7(("7 Sync"))
        P8(("8 Maintenance"))
    end
    D1[("D1 Tree: nodes, versions, grants, links")]
    D2[("D2 Chunk store: bytes, references, pins")]
    D3[("D3 Storage ledger: limit, used, reserved")]
    D4[("D4 Upload sessions")]
    D5[("D5 Chunks each person has sent")]
    D6[("D6 Change journal with audiences")]
    device -- "hashes and sizes" --> P1
    D1 -- "edit access?" --> P1
    D5 -- "sent before?" --> P1
    P1 -- "reserve" --> D3
    P1 -- "pin known chunks" --> D2
    P1 -- "new session" --> D4
    P1 -- "chunks to send" --> device
    device -- "chunk bytes" --> P2
    P2 -- "store and pin" --> D2
    P2 -- "received" --> D4
    P2 -- "remember" --> D5
    device -- "commit" --> P3
    P3 -- "file, version or conflicted copy" --> D1
    P3 -- "settle" --> D3
    P3 -- "references, unpin" --> D2
    P3 -- "ADDED or MODIFIED" --> D6
    device -- "download" --> P4
    holder -- "token" --> P4
    D1 -- "chunk list, under the read lock" --> P4
    D2 -- "verified bytes, no lock" --> P4
    collaborator -- "share, move, rename, copy, links, ownership" --> P5
    P5 -- "grants, places, owners" --> D1
    P5 -- "SHARED, MOVED, RENAMED" --> D6
    device -- "trash, restore, empty" --> P6
    P6 -- "trash marks, others' items sent home" --> D1
    P6 -- "credit" --> D3
    P6 -- "drop references" --> D2
    P6 -- "TRASHED, RESTORED, DELETED" --> D6
    device -- "changes since cursor" --> P7
    D6 -- "entries that concern this person" --> P7
    P7 -- "page and next cursor" --> device
    jobs --> P8
    P8 -- "expire sessions" --> D4
    P8 -- "collect unused chunks" --> D2
    P8 -- "compare counts" --> D3
```

Bytes and metadata take different paths. Chunk bytes go straight to the chunk store under the session's monitor. Only commit, a short metadata change, takes the tree's write lock and makes the file visible, all at once.

## 15. Design Patterns, Principles and Best Practices

### Design patterns

| Pattern | Where | Why it fits here |
|---|---|---|
| **Facade** | `DriveService` | Apps see one API; the tree, chunk store, ledger, sessions and journal stay hidden. |
| **Composite** | `Node`, `Folder`, `FileNode` | Folders and files share names, owners, grants, links and trash marks. Moving, trashing and sharing a folder work the same as on a file, and apply to everything inside. |
| **Sealed hierarchy** | `Node permits Folder, FileNode` | Switches over nodes are checked by the compiler (`entry`); no third kind can appear. |
| **Strategy** | `Chunker`: `FixedSizeChunker`, `ContentDefinedChunker` | The client picks how to cut; the server only sees hashes. A test compares both on the same edit. |
| **Content-addressable storage** (shared immutable values, as in Flyweight) | `ChunkStore` keyed by `ChunkHash` | One copy per distinct chunk, shared by every version, copy and person that uses it; integrity comes free, because the address is the checksum. |
| **Reference counting with leases** | References and pins in `ChunkStore`, plus the grace period | A chunk is deleted only when no version uses it, no upload relies on it, and nothing touched it for a day. |
| **Two-phase commit, in one process** | Reserve and pin at start, then settle and reference at commit | Uploads can run for hours without holding the tree lock, yet the file appears all at once and storage cannot be overcommitted. |
| **Idempotent receiver** | Commit returns the first result; a resent chunk is ignored; cancelling twice changes nothing | Mobile networks resend everything; nothing happens twice. |
| **Event journal** (change data capture) | `ChangeLog` with audiences before and after | Devices sync by cursor instead of comparing whole trees; people who lost access still hear about it. |
| **Proxy client** | `DriveClient` | The upload protocol (split, plan, send missing, commit) lives in one place, as it would in a desktop client. |
| **Guard** | `DriveService.node` | One place decides "not found", "in the trash" and "needs edit access" for every operation. |
| **Scrubber** | `DriveService.check` | Recomputes reference counts, pins, storage and tree links from scratch, as storage systems do to catch drift. |
| **Value objects** | `ChunkHash`, `FileVersion`, `UploadPlan`, `UploadResult`, `Entry`, `StorageItem`, `Change` | Immutable records, safe to share across threads and easy to assert on. |

### Principles

| Principle | How it shows up | Why |
|---|---|---|
| **Single responsibility** | The chunk store keeps bytes; the ledger counts storage; the tree answers questions about places and access; sessions track uploads; the journal records changes; the facade coordinates. | Each part is tested alone (11 component tests) and together (33 service tests). |
| **Open/closed** | A new chunker implements `Chunker`; a new change kind is an enum value. | Chunking policy changes without touching the server. |
| **Dependency inversion** | Clock and random source are injected. | Expiry, grace periods and trash ages are deterministic in tests; link tokens are reproducible in the demo. |
| **Separate data from metadata** | Chunk bytes never pass under the tree lock; commit is a small metadata change. | Slow uploads and downloads never block renames, shares or other commits. |
| **Least privilege, no oracles** | "Item not found" for no access; per-person known chunks. | Neither error messages nor deduplication reveal what exists. |
| **Make illegal states unrepresentable** | Sealed nodes; session states; a trashed subtree holds only its owner's items; names unique per folder. | Mistakes fail where they happen, and `check()` can verify the rules. |
| **Fail safe for people's data** | Conflicts become copies; trash sends others' items home; a stale base never overwrites; a pruned base still saves. | Losing someone's work is the one unrecoverable bug. |

### Best practices

| Practice | Where | Why |
|---|---|---|
| Verify bytes on every read | `ChunkStore.read` | Silent corruption is reported, never served. |
| Copy byte arrays in and out | `storeAndPin`, `read` | A caller changing its array later cannot change stored content. |
| A fixed lock order | Tree lock, then a session's monitor, then the chunk store or a ledger account | No deadlock, by construction. |
| Normalise names (NFC, case) | `cleanName`, `Tree.childNamed` | macOS, Windows and Linux spell the same name differently. |
| Messages written for people | Every `StorageException` | The app shows them as they are: "Your storage is full: this needs 20 bytes and 0 are free". |
| A consistency check after every scenario | `assertThat(drive.check()).isEmpty()` in the tests | Every test also proves the counts still agree. |
| Deterministic, adversarial tests | `MutableClock`, a seeded random source, virtual threads released together by a latch, a random stress test | Races are shown, not assumed. |

## 16. Concurrency and Thread Safety

| Shared state | Protection | Guarantee (and test) |
|---|---|---|
| Tree, links, journal | One `ReentrantReadWriteLock`: reads and upload starts on the read side, every change on the write side | Two people moving two folders into each other at once never make a cycle: exactly one of each pair succeeds (`crossingMovesNeverMakeACycle`). |
| An upload session | Its own monitor; sending a chunk takes no tree lock | Parallel chunk sends, resume, cancel and commit see one consistent state. |
| Commit retries | Session state checked and set under its monitor, inside the write lock | 10 commits at once: one file, one result (`aCommitRetriedManyTimesAtOnceSavesTheFileOnce`). |
| Storage limits | One monitor per account; `reserve` checks and adds in one step | 20 uploads at once into 100 bytes: exactly 5 (`uploadsAtTheSameMomentNeverOverfillStorage`); 50 reservations of 300 into 1,000: exactly 3 (`reservationsNeverGoOverTheLimit`). |
| Chunk counts | The chunk store's monitor; hashing and verification outside it | References and pins match the tree and the open uploads after every test, and after the stress test. |
| Chunks each person sent | A concurrent set per person, added to only after the chunk is stored | A plan never trusts a chunk that is not there; if one was collected since, `pin` fails and the chunk is asked for. |
| Downloads | Chunk list read under the read lock; bytes assembled after releasing it | A slow download never blocks commits; the grace period keeps its chunks (`theTrashEmptiesItselfAfterThirtyDays`). |
| The journal | Appended under the write lock, read under the read lock | A reader never sees change 7 before change 6 exists. |

**Lock order.** The tree lock comes first, then a session's monitor, then the chunk store or a ledger account. No code holding a later lock asks for an earlier one:
- `uploadChunk` and `expireUploads` never take the tree lock.
- `commit` and `check` take the tree lock before any session.

There is no cycle, so there is no deadlock.

**Why one lock for the tree.** A move must check for cycles against a tree nobody else is changing. With a lock per folder, two crossing moves would each lock different folders, and both cycle checks could pass. One write lock makes every metadata change atomic, and keeps the journal in a single order. The cost is that changes run one at a time. That is acceptable here because:
- bytes never pass under the lock;
- a metadata change takes microseconds;
- in production the tree is split by owner or shared drive, with the same rule inside each part.

**Virtual threads.** In Java 21, a virtual thread is pinned to its carrier thread while inside `synchronized`. The critical sections here are short and never wait on I/O, so pinning costs little (JDK 24 removes it).

**What the stress test checks.** Twelve workers do 60 random steps each, as three people:
- uploads, and edits from the version just read (some become conflicted copies);
- moves of files and folders, shares and unshares;
- trash, restore, copies, new folders;
- links joined, ownership offered and accepted;
- emptying the trash.

At least 60 steps must succeed, so the run means something; usually 120 to 320 of 720 do. Afterwards:
- `check()` finds nothing;
- every file each person owns downloads at its full size;
- after emptying every trash, expiring uploads and collecting garbage, `check()` still finds nothing, so no chunk still in use was deleted.

## 17. Edge Cases and Cross-Questions

| # | Interviewer asks | Answer | Test |
|---|---|---|---|
| 1 | A chunk repeated inside one file? | Sent once, stored once; the file is still charged at full size. | `uploadingSendsOnlyTheChunksTheDriveLacks` |
| 2 | One person saves the same file twice, or from a second device? | Sent once, stored once, charged twice. | `contentTwoPeopleUploadIsStoredOnceButSentByEach` |
| 3 | Two people upload the same file? | Both send it, so dedup reveals nothing; stored once; each pays. | `contentTwoPeopleUploadIsStoredOnceButSentByEach` |
| 4 | An edit to a small part of a big file? | Only changed chunks travel, even for an editor who never sent the rest; the owner pays. | `savingAnEditSendsOnlyTheChangedChunks` |
| 5 | One byte inserted at the start? | Fixed-size chunking changes every chunk; content-defined keeps almost all. | `contentDefinedChunksSurviveAnInsertion` |
| 6 | A chunk that was not declared, has the wrong size, is too large, or is sent twice; a commit too early; someone else's session? | Refused with a reason; a resent chunk is ignored. | `anUploadAcceptsOnlyTheChunksItDeclared` |
| 7 | The commit is retried 10 times at once? | One file, one result. | `aCommitRetriedManyTimesAtOnceSavesTheFileOnce` |
| 8 | The connection drops halfway? | `resume` lists only what is still missing. | `anInterruptedUploadResumesWhereItStopped` |
| 9 | An upload is cancelled or forgotten? | Reservation and pins go back; its chunks go after the grace period. | `abandonedUploadsGiveEverythingBack` |
| 10 | Twenty uploads start at once against a nearly full drive? | Reserved at start: exactly as many as fit. | `uploadsAtTheSameMomentNeverOverfillStorage`, `reservationsNeverGoOverTheLimit` |
| 11 | Do old versions count? | Every kept version counts; pruning gives storage back. | `everyKeptVersionCountsAgainstStorage`, `versionsArePrunedOldestFirst` |
| 12 | Two devices edit the same file offline? | The second becomes a conflicted copy that everyone who could open the file can open; the same edit twice is `UNCHANGED`. | `aStaleEditBecomesAConflictedCopy` |
| 13 | An edit from a version so old it was pruned, or from a version that never existed? | Saved as a conflicted copy; a future version is refused. | `anEditFromAPrunedVersionStillSaves` |
| 14 | Restore an old version, or the current one? | A new version with the old chunk list, no bytes copied; restoring the current content changes nothing. | `restoringAnOldVersionMakesItTheNewest` |
| 15 | The same name in another case, or another Unicode form? | The same name: uploads are numbered, interactive changes refused. | `aTakenNameGetsANumber` |
| 16 | An empty name, a slash, "..", 256 characters, renaming My Drive? | Each refused with its reason. | `namesAreChecked` |
| 17 | Listing order, items in the trash? | Folders first, then names ignoring case; trashed items left out. | `listingsShowFoldersFirstThenNames` |
| 18 | A file deep in a shared folder; a viewer tries to edit; an outsider guesses an id? | Inherited roles, strongest wins; "You need edit access"; "Item not found" for both real and made-up ids. | `accessIsInheritedFromFolders` |
| 19 | Unshare someone who also has access from a folder above; leave a share yourself? | The inherited access stays; anyone can remove their own grant. | `removingAGrantLeavesInheritedAccess` |
| 20 | A file moved out of a shared folder? | The old folder's people lose access and their devices are told to remove it; the new folder's people gain it. | `movingChangesInheritedAccess` |
| 21 | A viewer shares; someone shares ownership; shares with the owner; shares My Drive; an unknown person? | Each refused. | `editorsShareViewersDoNot` |
| 22 | Give a big file to someone without asking, or someone with no room? | An offer they must accept; acceptance needs room; a newer offer replaces an older one. | `ownershipMovesOnlyWhenAccepted` |
| 23 | A link: download without signing in, a file outside it, a replaced or removed link, joining, an editor joining a view link? | Works only inside its item and while it exists; joining adds a listed grant and never lowers access. | `linksGiveAccessUntilRemoved` |
| 24 | Move a folder into itself or its child, into a file, move My Drive, onto a taken name? | Each refused. | `aFolderCannotMoveIntoItself` |
| 25 | Two crossing moves at the same moment? | Exactly one wins; never a cycle. | `crossingMovesNeverMakeACycle` |
| 26 | What does a copy cost? | No new chunks; the copier pays. | `aCopySharesChunksButIsChargedToTheCopier` |
| 27 | A folder in the trash: its contents, an editor trying to trash or restore it? | Hidden until restored; only the owner can do either. | `trashingAFolderHidesEverythingInside` |
| 28 | Alice trashes a shared folder holding Bob's file, then empties her trash? | Bob's file goes to his My Drive first and survives; Alice's storage comes back. | `othersItemsGoHomeWhenAFolderIsTrashed` |
| 29 | Restore an item whose folder is in the trash, or whose name was taken? | To My Drive, numbered. | `aRestoredItemFindsAHome` |
| 30 | Thirty days in the trash; a download in progress when the purge runs? | Purged, storage back at once; chunks wait out the grace period. | `theTrashEmptiesItselfAfterThirtyDays`, `garbageCollectionWaitsForTheGracePeriod` |
| 31 | A device catching up, a page at a time; someone who lost access? | Changes that concern them, in order, with a cursor; losing access arrives as "remove". | `devicesCatchUpFromTheirOwnCursor`, `theJournalFiltersByAudienceAndPages` |
| 32 | A file moved into a folder its owner cannot open? | The owner still owns it, pays for it, and finds it in the storage view. | `theStorageViewListsEverythingYouPayFor` |
| 33 | Edit access removed during an upload? | Commit checks again and refuses; cancelling gives everything back. | `losingAccessDuringAnUploadStopsTheCommit` |
| 34 | The target folder trashed during an upload? | Commit refused until the folder is restored; the session waits. | `anUploadIntoATrashedFolderWaitsForItsRestore` |
| 35 | Everything at once? | The drive stays consistent. | `randomConcurrentUseKeepsTheDriveConsistent` |

## 18. Scaling to Production

- **Metadata.**
  - Keep nodes, manifests, grants, links and the journal in a database partitioned by owner or shared drive, with parent pointers. Most operations stay inside one partition, where a move is one transaction.
  - A move between partitions needs a distributed transaction (a globally consistent database such as Spanner), or a two-step move driven by an intent record.
  - Dropbox's metadata store, Edgestore, is a sharded design of this kind.
- **Permission checks.** Walking up costs O(depth) reads. Cache each folder's effective permissions, or use a relationship-based authorisation service in the style of Zanzibar. Its consistency tokens guarantee a check never uses data older than the change that removed someone's access.
- **Chunk storage.**
  - Store chunks in a blob store keyed by hash; hashes spread evenly over shards. Use object storage, or a dedicated block store (Dropbox built one called Magic Pocket).
  - Keep 3 replicas for hot data and erasure coding for cold data. Reed-Solomon with 6 data and 3 parity parts costs 1.5x the size and survives three lost parts. Place copies across zones.
- **Uploads.**
  - Clients send chunks in parallel, directly to the blob store, using short-lived signed URLs. The metadata service sees only hashes and sizes.
  - Commit is a metadata transaction that checks every chunk exists.
- **Deduplication index.**
  - Keep hash to location, size and reference count in a sharded key-value store.
  - Counts drift after crashes. Scrubbers sweep the manifests to repair them, and nothing is deleted before the grace period.
- **Downloads.**
  - Hand out signed URLs, and serve popular public links from a CDN.
  - A byte-range request maps to chunks through the manifest's running offsets.
- **Sync.**
  - Keep one journal per partition, each with its own sequence. A device keeps one cursor per partition it can see.
  - The server pushes a tiny "something changed" over a long-lived connection (long poll, WebSocket, mobile push), and the device then pulls.
  - A cursor older than the journal's retention gets "resync required": the device compares a full listing.
- **Storage counters.**
  - Keep one row per person, updated in the commit transaction.
  - Reservations carry a time to live.
  - A nightly job recomputes usage from the manifests.
- **Previews, search, virus scanning.** Run them as asynchronous workers fed by `ADDED` and `MODIFIED` changes, never in the upload path.
- **Security.**
  - Encrypt each chunk at rest, with keys in a key management service.
  - Link tokens and ids come from a secure random source; the demo seeds its source only to make its output repeatable.
  - Apply rate limits per person, per IP and per link.
- **Observability.** Track deduplication ratio, bytes saved, resume rate, conflict rate, garbage-collection backlog, scrubber findings and journal lag per device.

## 19. Design Decisions and Trade-offs

No design is best in every setting. Each row records what this solution chose, what else was considered, why the choice fits these requirements, and what it costs or when the alternative wins.

### Storage and uploads

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Unit of storage | Chunks addressed by SHA-256; a file version is a list of hashes | Whole files; blocks addressed by position | Deduplication across files and versions, resumable uploads, and integrity checks for free | One hash of metadata per chunk. Whole files win for small files, which are one chunk anyway |
| Where to cut | Content-defined (gear hash); fixed size also offered | Fixed size only; one hash per whole file | An insertion changes only nearby chunks, so edits and similar files deduplicate | More client CPU, and chunk sizes vary within the bounds. Fixed size wins for block-aligned data such as disk images and database files |
| Chunk size | At most 4 MiB; the demo averages about 10 KiB | Smaller; larger | Bigger chunks mean less metadata and fewer requests; smaller ones deduplicate better | A small edit to a big chunk resends the whole chunk; real systems tune sizes per file type |
| Bandwidth deduplication | Per person, plus the file being edited | Global: skip any chunk anyone has | No way to probe whether a file exists, and no claiming files by hash | Popular files are uploaded once per person; storage still keeps one copy |
| Storage deduplication | Global | Per person or per organisation | Every distinct chunk is stored once | A storage bug or lost key affects everyone who holds the chunk; per-organisation scope suits tenants who need isolation |
| Hash | SHA-256 | MD5 or SHA-1, where collisions can be built; a fast non-cryptographic hash | Collisions are infeasible, so the hash can serve as identity | CPU cost (hardware-accelerated in practice). A keyed hash would stop offline guessing, but breaks deduplication across people |
| Garbage collection | Reference counts, upload pins and a 24-hour grace period | Mark-and-sweep only; never delete | Space comes back gradually; pins and the grace period protect in-flight uploads and downloads | Counts can drift, so a scrubber is still needed (`check()`). Mark-and-sweep is simpler when deletes are rare |
| What is charged | The full size of every kept version, trash included | Deduplicated bytes; only the current version | Predictable and private: the bill does not depend on what strangers store | Heavy deduplicators pay for bytes the provider does not keep; some products leave version history uncharged |
| When storage is checked | Reserved when the upload starts | Checked at commit; overcommit allowed | Uploads started together cannot overfill, and a refusal comes before any bytes are sent | An abandoned upload holds its reservation until cancelled or expired |
| Upload lifetime | 24 hours, resumable | Minutes; unlimited | Long enough for big files on bad networks, while pins and reservations stay bounded | Abandoned uploads hold storage for up to a day; cancelling frees it at once |

### Tree, names and access

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Tree concurrency | One read-write lock over metadata | A lock per folder; a version per node with optimistic checks | Cycle checks and journal order are simply right; metadata changes take microseconds | Changes run one at a time; production splits the tree by owner, and moves between parts need care |
| Names | Unique per folder, ignoring case, after NFC | Duplicates allowed (Drive identifies items by id) | Paths are unambiguous and map onto desktop file systems for sync | Two people adding "notes.txt" get "notes (1).txt"; duplicates avoid that but break path-based sync |
| A taken name | Numbered for uploads, restores and copies; refused for create, rename and move | Always number; always refuse | Sync clients cannot ask; a person at a screen can choose | Two behaviours to explain |
| Access model | Roles added up going down the tree | A list per item; deny rules; lists copied when items are created | One share covers a whole project, and a move changes access predictably | A file deep inside cannot be hidden from someone with access above; deny rules allow that, but make checks and explanations harder |
| Owning a folder | Edit access to others' items inside | Full ownership of everything inside | Folder owners can organise, but cannot delete or give away other people's files | A folder owner cannot delete a file they dislike, only move it out |
| No access | "Item not found", as for a missing id | "Access denied" | Strangers learn nothing about which ids exist | Access problems are harder to debug, but anyone with access can see who has it |
| Links | Download without signing in; joining adds a listed grant | Live link access that ends when the link is removed, as in Drive | Everyone with access is listed and can be removed one by one | Removing the link does not remove people who joined; they are removed separately |
| Ownership transfer | An offer, then acceptance by someone with room | Immediate transfer | Nobody's storage fills up with files they never wanted | Two steps, and offers can sit unanswered |
| Who can move an item | Anyone with edit access to it and to the target | Only the owner; only within the owner's folders | Editors can organise a shared project | An editor can move someone's file into a folder its owner cannot open; the owner still finds it in the storage view |

### Versions, trash and sync

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Edits from an old version | A conflicted copy beside the file | Last writer wins; automatic merge; locking files | No edit is ever lost, and people see exactly what happened | Someone merges by hand. Real-time co-editing wins for documents edited live |
| Version retention | The last 100 per file | Keep for N days; keep everything; keep marked versions forever | Bounded storage, simple to explain. Drive's limit for uploaded files is similar: 100 versions or 30 days | A file saved every minute loses its history fast; time-based retention keeps a full day regardless |
| A base already pruned | A conflicted copy | Refuse the save | An offline device never loses its edit | The copy may repeat an old state |
| Trash with mixed owners | Others' items go home when the folder is trashed | Hide them until the purge; refuse to trash; delete them too | Nobody loses their own files, and the trash holds only the trasher's items | Restoring the folder does not bring the others' items back; their owners can move them back |
| Where a restore goes | The old folder, otherwise My Drive | Always the old folder; always My Drive | Most items go back where they were, and never somewhere unreachable | A restored item may land away from its project |
| Sync feed | One journal, each entry with its audience before and after | A feed per person written at change time; comparing listings | One write per change, and people who lost access hear about it | Each read skips entries for other people; one journal per partition fixes that at scale |
| Downloads and deletion | Chunk list under the lock, bytes outside it, 24-hour grace | Hold the lock while reading; pin chunks per download | A slow download never blocks writers | A deleted file's chunks linger for a day |

## 20. Interview Q&A

Follow-up questions an interviewer typically asks once the design is on the board. Try answering before reading the answer.

### Storage and deduplication

#### Q1. Why split files into chunks at all?

Chunks make four things possible:
- **Resumable uploads:** only missing chunks are sent.
- **Deduplication** across files and versions: each chunk is stored once.
- **Cheap edits:** only changed chunks travel.
- **Integrity checks:** a chunk's address is its checksum.

They also let a big file upload and download in parallel. A file becomes a manifest, the ordered list of chunk hashes for each version. Copies and restored versions are new manifests over the same chunks, so they cost no bytes.

#### Q2. Why content-defined chunking, and how does the gear hash choose boundaries?

With fixed-size chunks, inserting one byte at the start shifts every boundary, so every chunk changes. A content-defined chunker lets the content choose the cuts:
- After each byte it updates `hash = (hash << 1) + GEAR[byte]`.
- It cuts when the low bits are zero (`hash & (average - 1) == 0`), never before the minimum size, and always at the maximum.
- Shifting left pushes old bytes out of the low bits, so a boundary depends only on the last few bytes before it.

After an insertion, the boundaries line up again just after the edit, and later chunks are unchanged. In the demo, 12 of 13 chunks survive an insertion that changes all 15 fixed-size chunks. Every client must cut in the same places, so the gear table comes from a fixed seed.

#### Q3. Why address chunks by SHA-256? What about collisions?

The address serves as identity and checksum at once:
- equal bytes always get the same address;
- a damaged chunk no longer matches its address, which `ChunkStore.read` checks on every read.

SHA-256 collisions are infeasible to find. Even among 2^64 chunks, an accidental collision has a chance of about 2^-129. MD5 and SHA-1 are different: colliding inputs can be built on purpose there, and an attacker could then make one person's file serve someone else's bytes. As a second safeguard, the drive checks every declared chunk size against the stored size.

#### Q4. Two people upload the same file. Why does the second one still have to send it?

Skipping it would leak information. If the drive said "I already have this" for anyone's chunk:
- anyone could test whether a given file exists in the drive, for example a known letter where only one field varies;
- anyone holding a hash could claim the file without having its bytes.

So the plan skips only chunks this person sent before, or chunks of the file they are editing, which they can read anyway. Storage still keeps one copy: Bob's bytes are hashed, found to be present, and only pinned. The cost is bandwidth for popular files, in exchange for no side channel.

#### Q5. How do you know when a chunk can be deleted?

Each chunk counts references (one per use in a kept version) and pins (one per open upload that relies on it). When both reach zero, the chunk records when it became unused. Garbage collection deletes it only after it has stayed unused for the whole grace period, and any new pin restarts the wait.

Reference counts can drift after crashes in a real system, so a scrubber recomputes them from the manifests. Here, `check()` does that, and the tests run it after every scenario.

#### Q6. Why pins and a grace period on top of reference counts?

Reference counts alone leave two races:
- **Plan to commit.** The plan tells the client "you need not send chunk X" because the drive has it. If the last file using X were deleted before the commit, X could be collected, and the commit would reference a missing chunk. Pinning X when the plan is made prevents this.
- **Download.** A download reads the chunk list, then the bytes. If the file were purged in between, the chunks could be gone.

The grace period covers every reader that already holds a list: nothing is deleted until it has been unused for a day. Leases in distributed garbage collection work the same way.

#### Q7. How is storage charged when chunks are shared?

Each person pays for the full size of every kept version of the files they own, trash included, regardless of deduplication. The bill is predictable and private: it does not depend on what strangers store, and does not reveal it either. The provider keeps the savings from deduplication.
- A copy is charged to whoever copies.
- A new version is charged to the file's owner, even when an editor saved it.
- A conflicted copy is charged to the owner of the original.

### Uploads

#### Q8. Walk through uploading a 2 GB video on a bad connection.

1. The client splits the file into chunks, hashes them, and calls `startUpload` with the hashes and sizes.
2. The drive checks edit access, reserves 2 GB against the uploader's storage, and pins any chunks this person sent before. It returns the session with the missing chunks.
3. The client sends them, in parallel if it likes. Each one is checked against its declared hash and size, then stored and pinned.
4. If the connection drops, the client calls `resume` and sends only what is still missing.
5. `commit` takes the write lock and:
   - checks access again and makes the name unique;
   - turns the reservation into use and adds references;
   - adds the file and journals it.

The file appears all at once, complete: nobody ever sees half a video. An abandoned session expires after 24 hours and gives everything back.

#### Q9. Twenty uploads start at once on a nearly full drive. How do you stop them overfilling it?

Each upload reserves its full size when it starts, under the account's monitor. The check `used + reserved + size <= limit` and the addition happen in one step. Uploads that do not fit are refused at once, before any bytes are sent.

Checking at commit instead would let all twenty pass and overshoot together, or waste their whole transfer before failing. The test starts 20 uploads of 20 bytes against a 100-byte limit at the same moment, and exactly 5 succeed.

#### Q10. The commit request times out and the client retries. What happens?

The retry finds the session `COMMITTED` and returns the stored result: same file id, same version. Nothing is created twice. Ten simultaneous commits behave the same way, because the session's state is checked and set under its monitor, inside the write lock.

Sending a chunk again is harmless too: the session sees it is already pinned. After the session's lifetime it is forgotten. A very late retry gets "Upload not found", and the client then lists the folder to find the file.

#### Q11. The uploader loses access, or the folder is trashed, during the upload. What happens?

Access is checked again at commit, not only at the start, because hours may pass in between:
- if edit access was removed, the commit gets "Item not found";
- if the folder is in the trash, it gets "This item is in the trash; restore it first".

The session stays open, so the client can cancel (giving back the reservation and pins) or commit again after a restore. Nothing half-done is ever visible.

### Versions and conflicts

#### Q12. Two devices edit the same file offline. What happens when both come online?

Each save carries the version it was edited from:
- The first save finds its base is still current, and becomes version 2.
- The second finds the current version is 2 but its base is 1. Instead of overwriting, the drive saves it beside the file as "plan (conflicted copy 2026-11-27 Bob).txt". The copy is owned and paid for by the file's owner, and carries the file's grants, so everyone who could open the file can open it.
- If the second save's content equals version 2, nothing is saved.

A base so old it was pruned also gives a conflicted copy, never an error.

#### Q13. Why not last writer wins, or an automatic merge?

- **Last writer wins** silently destroys the first edit, and its author may never notice.
- **Automatic merging** works for structured text (code, or documents edited through operational transforms or CRDTs), but not for arbitrary files: a merged photo or binary spreadsheet is garbage.
- **A conflicted copy** keeps both edits and shows what happened. People resolve it, which is rare in practice.

Live co-editing belongs in a document service with real-time collaboration, not in a file store.

#### Q14. How does restoring an old version work, and why does it copy no bytes?

`restoreVersion` adds a new version whose manifest is the old version's chunk list.
- The chunks already exist and are simply referenced again, so no bytes move. Only the owner is charged, for the new version's full size.
- History stays linear: version 3 is "version 1 again".
- Restoring the current content changes nothing.
- Versions beyond the limit are pruned, as after any save.

### Tree, names and access

#### Q15. How do you check whether someone can open a file deep inside a shared folder?

Walk from the file up to its root, and take the strongest role found:
- the file's owner is the owner;
- a grant on the file or any folder above gives that role;
- owning a folder above gives edit access.

This costs O(depth). Edit access is the most anyone but the owner can have, so the walk stops once it finds it. In production, folders cache their effective permissions, or a Zanzibar-style authorisation service answers the checks. Its consistency tokens guarantee no check uses data older than the latest change.

#### Q16. Why does someone without access get "Item not found" instead of "Access denied"?

"Access denied" confirms the item exists, and ids leak through links, logs and screenshots. Answering exactly as for a made-up id reveals nothing; the test checks that both messages are identical. People who can see the item but lack the role get the precise reason ("You need edit access to do this"), because they already know it exists.

#### Q17. How do you stop two moves from creating a cycle?

Suppose A moves into B while B moves into A. Each move could pass a cycle check against the old tree, leaving A and B as each other's parents, cut off from the root.

Here every move runs under the tree's write lock. The second move sees the first already done, finds its target inside the folder it is moving, and gets "You cannot move a folder into itself or one of its subfolders". The test runs 100 such pairs at once, and exactly 100 moves succeed.

In a database, the same effect comes from a transaction that locks the moved node and the target's ancestor chain, or from running moves one at a time per tree.

#### Q18. Why are names unique per folder, and how are they compared?

Unique names give every item one unambiguous path, which sync clients need to mirror the tree onto a local disk. Names are compared:
- after Unicode NFC normalisation, because macOS often sends "e" plus a combining accent where Windows sends "é";
- ignoring case, because Windows and macOS file systems usually ignore it.

Google Drive itself allows duplicate names, because it identifies items by id. That suits a web interface, but makes local sync awkward.

#### Q19. How do share links work, and how are they revoked?

A link is a 128-bit random token mapped to an item.
- Anyone holding it can download that file, or any file in that folder, without signing in. The check walks up from the file: the linked item must be above it, with nothing in the trash on the way.
- Revoking means deleting the token, or creating a new link, which replaces it. It stops working at once.
- A signed-in person who joins with a link gets a direct grant, which is listed and can be removed. They keep it after the link is removed; that is this design's choice.

Tokens must come from a secure random source such as `SecureRandom`.

#### Q20. Why does ownership transfer need the new owner to accept?

The new owner pays for the file. With an immediate transfer, anyone could fill someone else's storage, or make them responsible for content, by "giving" them files. So:
1. The owner offers; nothing changes yet.
2. The candidate accepts, which works only if they have room.
3. Their storage is charged, the old owner's is credited, and the old owner keeps edit access.

A newer offer replaces an older one.

### Trash

#### Q21. Alice trashes a shared folder that contains Bob's file. What happens to Bob's file?

Before the folder goes to the trash, every item inside owned by someone else moves to its owner's My Drive, numbered if the name is taken there. Bob keeps his file and his access. Alice's trash holds only her own items, so emptying it can never delete Bob's work.

The alternative is to hide Bob's file inside Alice's trash until she purges it, which would leave Bob without his own file for up to 30 days. The cost of this design is that restoring the folder does not bring Bob's file back into it.

#### Q22. How does restore decide where the item goes?

- It goes back to its old folder, unless that folder is also in the trash, or the owner can no longer open it. Then it goes to the owner's My Drive.
- If the name was taken meanwhile, the item gets a number.
- Only the owner can restore. An item not in their trash gets "Item not found in your trash".

### Sync and scale

#### Q23. How does a device keep its local copy in sync?

Every change goes into a journal with a sequence number, plus the people who could see the item before and after it.
- A device keeps the last sequence it processed, and asks for the changes after it, a page at a time.
- Each entry says "show or refresh" (visible after the change) or "remove" (visible before, not after), so people who just lost access hear about it too.
- When a folder becomes visible, the device lists it to fetch its contents.

In production, the server pushes a small "something changed" message and the device then pulls. A cursor older than the journal's retention gets "resync required", and the device compares a full listing.

#### Q24. How would you scale this to billions of files?

Separate metadata from bytes:
- **Metadata** (nodes, manifests, grants, journal) lives in a database partitioned by owner or shared drive. Most operations stay inside one partition; moves between partitions need a distributed transaction.
- **Chunks** live in a blob store sharded by hash, replicated or erasure coded across zones. Clients upload them directly, using signed URLs.
- **The deduplication index** (hash, size, reference count) lives in a sharded key-value store.
- **Permission checks** are cached, or answered by an authorisation service.
- **Background workers**, fed by the journal, collect garbage, scrub, and build previews, search indexes and virus scans.

#### Q25. How do you detect corruption or counting drift?

Two layers:
- **Every read** verifies the chunk against its hash, so silent corruption is detected. In production, the chunk is then repaired from a replica or from parity.
- **A scrubber** periodically recomputes what the counters should be:
  - reference counts from all manifests, and pins from open uploads;
  - storage used from owned files, and reserved from open sessions;
  - tree invariants: every child listed by its parent, no cycles, unique names, and trashed subtrees holding only their owner's items.

Here that scrubber is `check()`, run after every test scenario and after the stress test.

#### Q26. How would you add end-to-end encryption, or real-time collaboration?

**End-to-end encryption.**
- Clients encrypt chunks with keys the server never sees.
- Deduplication across people stops working, unless the encryption is convergent (the key is derived from the content). But that brings back the existence test, for anyone who can guess the content. So most end-to-end designs deduplicate only within one person's data.
- Sharing then means wrapping each file's key with every recipient's public key.

**Real-time collaboration** needs a different model: a document service that applies operations (operational transforms or CRDTs) and saves snapshots into the file store, rather than whole-file versions.

## 21. Complexity

| Operation | Time |
|---|---|
| Start an upload | O(c) for c chunks: one reservation, one pin attempt per distinct chunk |
| Send a chunk | O(size) to hash and copy it |
| Commit | O(c + depth), plus O(chunks dropped) when old versions are pruned |
| Download | O(file size) to read and verify, outside the lock |
| Role check, path, audience | O(depth); an audience also adds up the grants on the way |
| List a folder | O(k log k) for k children |
| Move | O(depth) for the cycle check and the audiences |
| Trash a folder | O(subtree) to send others' items home |
| Delete for good | O(subtree × versions × chunks per version) reference drops |
| Changes since a cursor | O(journal entries scanned) |
| Storage view, shared with me, trash | O(nodes) here; an index per person in production |
| Garbage collection; `check()` | O(chunks); O(nodes + chunks + sessions) |
| Memory | O(distinct chunk bytes + nodes + versions × chunks per version + journal entries) |

## 22. Interview Plan (60-90 min)

| Minutes | Focus |
|---|---|
| 0-8 | Clarify: chunking, deduplication scope, ownership and roles, names, versions, trash, storage limits, sync. |
| 8-18 | Entities and class diagram; keeping metadata apart from bytes. |
| 18-35 | Chunks: content addressing, fixed versus content-defined cutting, the upload protocol, the privacy rule. |
| 35-48 | Versions, conflicted copies, restoring versions; storage reserved at upload start. |
| 48-60 | The tree and access: inherited roles, "not found", links, ownership offers, cycles under concurrent moves. |
| 60-72 | Trash with mixed owners; references, pins, grace-period garbage collection, the scrubber. |
| 72-90 | The sync journal and scaling: partitioned metadata, blob storage, permission services, notifications. |

## 23. Project Structure and How to Run

```
file-storage-system-google-drive/
├── src/main/java/com/lld/filestorage/
│   ├── FileStorageDemo.java, StorageException.java
│   ├── drive/     DriveService, Tree, UploadSession, DriveSettings, User, Entry, StorageItem
│   ├── chunk/     ChunkHash, Chunker, FixedSizeChunker, ContentDefinedChunker, ChunkStore
│   ├── node/      Node, Folder, FileNode, FileVersion
│   ├── access/    Role, ShareLink
│   ├── quota/     QuotaLedger
│   ├── sync/      ChangeLog, Change, ChangeKind, ChangeView, ChangePage
│   ├── upload/    ChunkRef, UploadPlan, UploadResult
│   └── client/    DriveClient
└── src/test/java/com/lld/filestorage/
    ├── support/MutableClock.java
    ├── ComponentsTest.java     (hashes, both chunkers, the chunk store and its garbage collection, storage
    │                            reservations, roles, the journal, version pruning)
    └── DriveServiceTest.java   (uploads and deduplication, resumes, retries, storage limits, versions and
                                 conflicts, names, access, links, ownership, moves, copies, trash, sync,
                                 the storage view, a random stress test)
```

```bash
mvn -pl file-storage-system-google-drive test
mvn -q -pl file-storage-system-google-drive compile exec:java
```

An excerpt of the demo's output:

```
2. Uploading: only the chunks the drive lacks travel
  Alice's laptop uploads holiday.mov, 300,000 bytes in 30 chunks: sent 300,000 bytes
  Alice's phone saves the same video in Backup: sent 0 bytes
  Bob uploads the same video: sent 300,000 bytes, because nobody may learn what others store
  Stored once: 300,000 bytes. Charged: Alice 600,000 bytes, Bob 300,000 bytes

3. Editing: content-defined chunks survive an insertion
  After an insertion near the start, fixed 8 KiB chunks keep 0 of 15; content-defined chunks keep 12 of 13
  Saving version 2 of thesis.txt sends 14,003 bytes of 120,053 bytes

9. Trash: nobody loses their files when someone else tidies up
  Alice trashes Team. Bob's notes go home to /My Drive/bob-notes.txt
  Bob opens plan.txt: refused, "This item is in the trash; restore it first"
```
