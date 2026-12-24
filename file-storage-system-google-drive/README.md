# <span style="color:hsl(201,80%,58%)">File Storage System (Google Drive)</span>

Design a file store like Google Drive: people upload files, share folders, and see the same files on every device.

**The design in one breath:** the bytes and the folder tree are kept apart. A file is cut into chunks, and each chunk is stored once under the hash of its content. A file version is only a list of those hashes. An upload sends the missing chunks first, at its own pace, and then one short *commit* adds the file to the tree. All changes to the tree take one lock, so the tree is always in order.

This page is the explanation you can give aloud. The questions that usually come next are in [FOLLOW-UPS.md](FOLLOW-UPS.md).

---

<a id="table-of-contents"></a>
## <a name="h-00-table-of-contents"><img src="images/icons/heading/README/00-table-of-contents.svg" height="36" align="middle" alt="Table of contents"></a>

1. [Requirements](#1-requirements)
2. [The main objects](#2-the-main-objects)
3. [The decisions that matter](#3-the-decisions-that-matter)
4. [How an upload flows](#4-how-an-upload-flows)
5. [When two users act at once](#5-when-two-users-act-at-once)
6. [What changes at scale](#6-what-changes-at-scale)
7. [Run it](#7-run-it)

---

<a id="1-requirements"></a>
## 1. <a name="h-01-requirements"><img src="images/icons/heading/README/01-requirements.svg" height="36" align="middle" alt="Requirements"></a>

Saving bytes under a name is easy. These parts are not:

- **Big files on bad networks.** A dropped connection must not mean starting again, and an edit should send only what changed.
- **Two devices edit the same file offline.** Both edits must survive.
- **Sharing a folder** shares everything inside it, as viewer or editor. A link does the same for people without an account.
- **Folders hold files of several owners.** When I tidy up my folder, your file in it must not disappear.
- **Storage limits** must hold even if twenty uploads start at once.
- **Every device catches up** on what changed since it last asked, including files it may no longer see.

Assumptions to agree on first:

- Whoever uploads a file owns it and pays for it, with every old version and with what is in the trash. 100 versions are kept.
- Names are unique in a folder, ignoring case. Google Drive itself allows duplicates, but a folder on a laptop can't hold them.
- Items stay 30 days in the trash.
- Search, previews and editing a document together are out of scope.

<a id="2-the-main-objects"></a>
## 2. <a name="h-02-the-main-objects"><img src="images/icons/heading/README/02-the-main-objects.svg" height="36" align="middle" alt="The main objects"></a>

```mermaid
classDiagram
    direction LR
    class DriveService {
        +startUpload(userId, folderId, name, chunkRefs) UploadPlan
        +uploadChunk(userId, sessionId, content)
        +commit(userId, sessionId) UploadResult
        +download(userId, fileId) byte[]
        +move(userId, nodeId, newParentId)
        +share(userId, nodeId, granteeId, role)
        +changes(userId, cursor, limit) ChangePage
    }
    class UploadSession {
        -Set~ChunkHash~ missing
        -Set~ChunkHash~ pinned
        -State state
    }
    class Tree {
        ~roleOf(userId, node) Role
        ~audience(node) Set~String~
    }
    class Node {
        <<sealed>>
        -String ownerId
        -Map~String, Role~ grants
        -Instant trashedAt
    }
    class FileVersion {
        +int number
        +List~ChunkHash~ chunks
        +long size
    }
    class ChunkStore {
        +storeAndPin(content) ChunkHash
        +addReference(hash)
        +collectGarbage() int
    }
    class QuotaLedger {
        +reserve(userId, bytes) boolean
        +settle(userId, reserved, used)
    }
    class ChangeLog {
        +append(nodeId, kind, at, before, after)
        +since(userId, cursor, limit) ChangePage
    }
    DriveService --> UploadSession : open uploads
    DriveService --> Tree
    DriveService --> ChunkStore
    DriveService --> QuotaLedger
    DriveService --> ChangeLog
    Tree --> Node
    Node <|-- Folder
    Node <|-- FileNode
    FileNode --> FileVersion
    FileVersion ..> ChunkStore : names chunks by hash
```

- `DriveService` is the front door. It checks access and holds the lock on the tree.
- `Tree` holds the folders and files as `Node`s, and answers "who may do what here?".
- `FileNode` has a list of `FileVersion`s. A version holds no bytes, only the hashes of its chunks in order.
- `ChunkStore` holds the bytes: each distinct chunk once, whoever uploaded it.
- `UploadSession` is one upload in progress. It knows which chunks are still missing.
- `QuotaLedger` keeps three numbers per person: limit, used and reserved.
- `ChangeLog` is the list of all changes in order. Devices read it to stay in sync.
- `DriveClient` is the device's side: it cuts the file with a `Chunker` and sends what the drive asks for.

<a id="3-the-decisions-that-matter"></a>
## 3. <a name="h-03-the-decisions-that-matter"><img src="images/icons/heading/README/03-the-decisions-that-matter.svg" height="36" align="middle" alt="The decisions that matter"></a>

### A file is a list of chunk hashes

A chunk's address is the SHA-256 of its bytes, its `ChunkHash`. Several things follow from this one idea:

- The same content has the same address, so it is stored once.
- A copy or a restored old version is a new list of the same hashes. No bytes move.
- After a broken connection, the client sends only the chunks that are still missing.
- On every read the chunk is hashed again. A damaged chunk is noticed, not delivered.

Where to cut matters too. With a cut every 8 KB, one byte inserted at the start shifts every chunk after it, and all of them look new. `ContentDefinedChunker` lets the content decide: it cuts where a rolling hash of the last few bytes has a certain pattern. After an insertion the cuts fall in the same places again. In the demo, an insertion near the start of a 120 KB text keeps 12 of 13 chunks this way, and 0 of 15 with fixed sizes.

One trap: if the drive skipped *every* chunk it already has, anyone could test whether some file exists, just by offering its hashes. So the drive skips only chunks that this person has sent before, or that belong to the file being edited. Everyone else's chunks are stored once but must still be sent.

### Reserve and send first, commit at the end

An upload can take hours, so it must not hold a lock. It works in three steps:

1. **Start:** check access, *reserve* the full size against the storage limit, and answer with the missing chunks.
2. **Send:** the chunks go straight to the `ChunkStore`. Nobody sees the file yet.
3. **Commit:** check access again, turn the reservation into use, and add the file to the tree, all under the lock.

So nobody ever sees half a file. An upload that is given up loses its reservation when it is cancelled, or after 24 hours.

### Access flows down, and nobody loses their own files

`Tree.roleOf` walks from an item up to the root and takes the strongest role it finds. Sharing a folder is therefore a single entry, however much is inside. Someone with no role gets "Item not found", the same answer as for an id that doesn't exist.

The owner of a folder can edit other people's files inside it, but not delete them. When the folder goes to the trash, those files first move to their owners' own "My Drive".

<a id="4-how-an-upload-flows"></a>
## 4. <a name="h-04-how-an-upload-flows"><img src="images/icons/heading/README/04-how-an-upload-flows.svg" height="36" align="middle" alt="How an upload flows"></a>

```mermaid
sequenceDiagram
    participant C as DriveClient
    participant D as DriveService
    participant Q as QuotaLedger
    participant S as ChunkStore
    C->>C: cut into chunks, hash each
    C->>D: startUpload(folder, "holiday.mov", hashes and sizes)
    D->>Q: reserve(full size)
    D->>S: pin(chunks this person sent before)
    D-->>C: UploadPlan: session S7, missing chunks
    loop each missing chunk
        C->>D: uploadChunk(S7, bytes)
        D->>S: storeAndPin(bytes)
    end
    C->>D: commit(S7)
    Note over D: tree lock: check access again, add the file
    D->>Q: settle(reservation becomes use)
    D->>S: addReference, then unpin
    D-->>C: CREATED, version 1
```

If the connection drops, the client calls `resume(S7)` and gets the chunks that are still missing. If the answer to `commit` is lost, it commits again and gets the first result: the session remembers it.

**Pins** close a gap. The drive has told the client "you needn't send this chunk", and before the commit the last file using it is deleted. The pin keeps the chunk alive for the upload. Garbage collection deletes a chunk only when no version refers to it, no upload pins it, and it has been unused for a day. That day also protects a download which has already read its list of hashes.

<a id="5-when-two-users-act-at-once"></a>
## 5. <a name="h-05-when-two-users-act-at-once"><img src="images/icons/heading/README/05-when-two-users-act-at-once.svg" height="36" align="middle" alt="When two users act at once"></a>

There are two kinds of lock. One read-write lock guards the tree, the links and the change log. Sending and reading bytes never takes it, except for a moment to look up the list of hashes. The upload session, the chunk store and each storage account have small locks of their own, always taken after the tree lock, so there is no deadlock.

- **Two people edit the same file.** Each save says which version it started from. The first becomes version 2. The second started from version 1, so it is saved beside the file as "plan (conflicted copy 2026-11-27 Bob).txt". No edit is lost, and people decide what to keep.
- **Two moves cross.** Alice moves folder A into B while Bob moves B into A. With a lock per folder, both checks could pass and the two folders would hang in a circle, cut off from the root. With one lock, the second move sees the first and is refused.
- **Twenty uploads into a nearly full drive.** The check and the reservation are one step, so only as many start as fit. Checking at the end would waste the transfer, or let all twenty through.
- **A commit is sent ten times.** The session is committed once, and all ten get the same answer.
- **Access is taken away during an upload.** The commit checks again and refuses.

`DriveServiceTest` plays each of these, most of them with virtual threads that start together. One more test lets 12 workers do random things at once, and then `check()` recounts every chunk and every byte from scratch.

<a id="6-what-changes-at-scale"></a>
## 6. <a name="h-06-what-changes-at-scale"><img src="images/icons/heading/README/06-what-changes-at-scale.svg" height="36" align="middle" alt="What changes at scale"></a>

- **Bytes and metadata become separate systems.** Chunks go to object storage by their hash, and clients send them there directly with signed URLs. The tree lives in a database.
- **The one lock becomes one per part of the tree.** Split the database by owner or by shared drive. Most changes stay inside one part and are one transaction. A move between two parts needs a distributed transaction.
- **Access checks are cached,** or answered by a separate permission service in the style of Google's Zanzibar.
- **The change log is split like the tree.** The server sends a small "something changed" to the device, and the device then asks for the changes.
- **Counts drift after crashes.** A background job does what `check()` does here: it recounts references and storage from the file versions.

<a id="7-run-it"></a>
## 7. <a name="h-07-run-it"><img src="images/icons/heading/README/07-run-it.svg" height="36" align="middle" alt="Run it"></a>

From the repository root:

```bash
mvn -pl file-storage-system-google-drive verify                 # build and test
mvn -q -pl file-storage-system-google-drive compile exec:java   # demo: sharing, a conflict, sync, trash, a full drive
```

To read the code, start with `startUpload`, `uploadChunk` and `commit` in `DriveService`, then `ChunkStore` and `Tree.roleOf`.

In an interview, write only `FileNode`, `FileVersion`, `ChunkStore` and the three upload steps. Links, ownership and the trash are there to talk about.
