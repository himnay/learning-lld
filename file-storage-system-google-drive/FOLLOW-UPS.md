# <span style="color:hsl(339,80%,58%)">File Storage System: follow-up questions</span>

What an interviewer tends to ask after the explanation in [README.md](README.md). The last column of the first tables names the test that shows the answer.

---

<a id="table-of-contents"></a>
## <a name="h-00-table-of-contents"><img src="images/icons/heading/FOLLOW-UPS/00-table-of-contents.svg" height="36" align="middle" alt="Table of contents"></a>

1. [Edge cases](#1-edge-cases)
2. [Design choices and their price](#2-design-choices-and-their-price)
3. [Questions and answers](#3-questions-and-answers)

---

<a id="1-edge-cases"></a>
## 1. <a name="h-01-edge-cases"><img src="images/icons/heading/FOLLOW-UPS/01-edge-cases.svg" height="36" align="middle" alt="Edge cases"></a>

**Uploads and storage**

<img src="images/tables/FOLLOW-UPS/edge-cases.webp" width="860" alt="Table: Edge cases (a chunk appears twice in one file?, two people upload the same file?, the client sends a chunk it didn't declare, or with the wrong size?, the connection drops halfway?, the upload is never …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Edge cases -->
| What if... | Then | Test |
|---|---|---|
| a chunk appears twice in one file? | Sent once, stored once. The file still counts with its full size | `uploadingSendsOnlyTheChunksTheDriveLacks` |
| two people upload the same file? | Both send it, it is stored once, and each pays | `contentTwoPeopleUploadIsStoredOnceButSentByEach` |
| the client sends a chunk it didn't declare, or with the wrong size? | Refused. A chunk sent twice is ignored | `anUploadAcceptsOnlyTheChunksItDeclared` |
| the connection drops halfway? | `resume` lists what is still missing | `anInterruptedUploadResumesWhereItStopped` |
| the upload is never finished? | It expires after 24 hours and gives back its reservation and pins | `abandonedUploadsGiveEverythingBack` |
| the folder goes to the trash during the upload? | The commit is refused until the folder is restored; the session waits | `anUploadIntoATrashedFolderWaitsForItsRestore` |
| the editor isn't the owner? | The owner pays for the new version | `savingAnEditSendsOnlyTheChangedChunks` |

</details>

**Versions and names**

<img src="images/tables/FOLLOW-UPS/what-if-then-test.webp" width="700" alt="Table: What if..., Then, Test (both people made the same change?, the edit started from a version that has been dropped since?, someone restores an old version?, the name is taken?, &quot;é&quot; is typed as one character, or …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| What if... | Then | Test |
|---|---|---|
| both people made the same change? | Nothing is saved: `UNCHANGED` | `aStaleEditBecomesAConflictedCopy` |
| the edit started from a version that has been dropped since? | It is saved as a conflicted copy, not refused | `anEditFromAPrunedVersionStillSaves` |
| someone restores an old version? | It becomes the newest one, with the old list of chunks | `restoringAnOldVersionMakesItTheNewest` |
| the name is taken? | An upload gets a number, "report (1).txt". Creating, renaming and moving are refused, because there a person can choose | `aTakenNameGetsANumber` |
| "é" is typed as one character, or as "e" plus an accent? | The same name: names are stored in Unicode NFC | `aTakenNameGetsANumber` |

</details>

**Sharing**

<img src="images/tables/FOLLOW-UPS/what-if-then-test-2.webp" width="860" alt="Table: What if..., Then, Test (a file is moved out of a shared folder?, someone is removed from a file but still has the folder?, a link is removed?, someone gives away a huge file?, the person is removed before …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| What if... | Then | Test |
|---|---|---|
| a file is moved out of a shared folder? | The old folder's people lose it, the new folder's people get it, and the devices of both are told | `movingChangesInheritedAccess` |
| someone is removed from a file but still has the folder? | They keep what the folder gives them | `removingAGrantLeavesInheritedAccess` |
| a link is removed? | It stops working at once. People who signed in with it keep a listed grant, which is removed like any other | `linksGiveAccessUntilRemoved` |
| someone gives away a huge file? | Nothing happens until the other person accepts, and they need room for it | `ownershipMovesOnlyWhenAccepted` |
| the person is removed before accepting? | The offer goes with their grant | `removingAccessWithdrawsAnOwnershipOffer` |
| a file ends up in a folder its owner can't open? | They still own it, pay for it, and find it in `storageOf` | `theStorageViewListsEverythingYouPayFor` |

</details>

**Trash and sync**

<img src="images/tables/FOLLOW-UPS/what-if-then-test-3.webp" width="860" alt="Table: What if..., Then, Test (my folder in the trash contains your file?, the folder in the trash contains a file you may only read?, an item is restored but its folder is gone?, a download is running when the file …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| What if... | Then | Test |
|---|---|---|
| my folder in the trash contains your file? | Yours goes to your "My Drive" first | `othersItemsGoHomeWhenAFolderIsTrashed` |
| the folder in the trash contains a file you may only read? | Your devices are told about that file, even if you never saw the folder | `trashingAFolderTellsPeopleWhoHaveOnlyAFileInside` |
| an item is restored but its folder is gone? | It goes to "My Drive", with a number if the name is taken | `aRestoredItemFindsAHome` |
| a download is running when the file is deleted for good? | It finishes: chunks stay for another day | `theTrashEmptiesItselfAfterThirtyDays` |
| a device has been offline for a week? | It reads the changes page by page from its last position | `devicesCatchUpFromTheirOwnCursor` |

</details>

**What the model leaves out:**

- A name that gets a number or "conflicted copy" may grow past the limit of 255 characters.
- The change log is never shortened. A real one keeps some weeks, and an older device compares everything afresh.
- If someone loses a folder but was also given one file inside it, their device only hears that the folder is gone. It then asks `sharedWithMe` for the file.
- Links have no password and no end date.

<a id="2-design-choices-and-their-price"></a>
## 2. <a name="h-02-design-choices-and-their-price"><img src="images/icons/heading/FOLLOW-UPS/02-design-choices-and-their-price.svg" height="36" align="middle" alt="Design choices and their price"></a>

<img src="images/tables/FOLLOW-UPS/design-choices-and-their-price.webp" width="816" alt="Table: Design choices and their price (Chunks named by their hash, Cuts chosen by the content, Chunks of at most 4 MB, Skip only chunks the person sent before, Everyone pays full size, Reserve at the start, A …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Design choices and their price -->
| Choice | Instead of | Why | The price |
|---|---|---|---|
| Chunks named by their hash | Whole files | Resume, small edits, and a check on every read | One hash of metadata per chunk |
| Cuts chosen by the content | Cuts every N bytes | An insertion changes only nearby chunks | More work for the client. Fixed sizes are better for disk images and databases, which change in place |
| Chunks of at most 4 MB | Smaller ones | Less metadata, fewer requests | A small edit sends a whole chunk |
| Skip only chunks the person sent before | Skip every chunk the drive has | Nobody can probe for other people's files | Popular files travel once per person |
| Everyone pays full size | Pay for the stored bytes only | The bill doesn't depend on strangers | The provider keeps the savings |
| Reserve at the start | Check at the end | No upload is wasted, no limit exceeded | An abandoned upload blocks space for up to a day |
| A conflicted copy | Last save wins | No edit is lost | A person has to merge |
| One lock for the tree | A lock per folder | Moves can't form a circle, and the changes have one order | Changes run one at a time. They are short, because no bytes move under the lock |
| Roles only add up going down | Deny rules | Easy to explain and to check | A file deep inside can't be hidden from someone who has the folder |
| "Item not found" without access | "Access denied" | Nobody learns that an id exists | Access problems are harder to diagnose |
| Joining by link adds a grant | Access ends with the link, as in Google Drive | You see everybody who has access | Removing the link doesn't remove those people |
| Count references, and wait a day | Search for unused chunks now and then | Space comes back steadily | Counts can drift, so something must recount them |

</details>

**What it costs to run.** Starting and committing an upload take time in proportion to the number of chunks. A role check walks up the folders, so it depends on the depth only. `trashOf`, `storageOf` and `sharedWithMe` look at every node; a real system keeps an index per person.

<a id="3-questions-and-answers"></a>
## 3. <a name="h-03-questions-and-answers"><img src="images/icons/heading/FOLLOW-UPS/03-questions-and-answers.svg" height="36" align="middle" alt="Questions and answers"></a>

### Which design patterns are in here?

- **Composite:** `Folder` and `FileNode` are both a `Node`, so moving, sharing and trashing work the same for one file and for a folder full of them.
- **Strategy:** `Chunker` decides where to cut, with `FixedSizeChunker` and `ContentDefinedChunker`.
- **Facade:** apps talk only to `DriveService`; the tree, the chunks and the accounts stay behind it.
- **Shared immutable values, as in Flyweight:** every version, copy and person that uses a chunk points to the same one in `ChunkStore`.

### Why is a hash safe as an address? What if two chunks have the same one?

With SHA-256 nobody knows how to produce two contents with the same hash, and it doesn't happen by accident either: even with 2^64 chunks the chance is about 2^-129. With MD5 or SHA-1 an attacker *can* build such a pair, and could then have their bytes delivered inside somebody else's file.

### How does the content decide where to cut?

For each byte the chunker computes `hash = (hash << 1) + GEAR[byte]`, where `GEAR` is a fixed table of random numbers. It cuts when the lowest bits of the hash are all zero. For an average of 8 KB that is 13 bits, which happens by chance once in 8,192 bytes.

Every step shifts older bytes further up, out of those 13 bits. So only the last 13 bytes decide about a cut, not the position in the file. A minimum and a maximum size prevent very small and very large chunks. All clients need the same table, or their cuts would differ.

### Has skipping known chunks really been a security problem?

Yes. Early versions of a popular sync service skipped every chunk the service had. Researchers showed that this reveals whether a certain file exists. A tool called Dropship went further: whoever had only the hashes of a file could claim it and download it.

### How does a device stay in sync?

Each change in the `ChangeLog` has a number and two lists: who could see the item before, and who can see it after. The device remembers the last number it has seen and asks for what came later. If the person is in the second list, the device shows or refreshes the item. If they are only in the first, it removes its copy. Without the first list, people who lose access would never hear about it.

### Why not merge two edits automatically?

That works for text, if you know its structure. A merged photo or spreadsheet file is garbage. Editing together live needs another kind of system, a document service that exchanges small operations instead of whole files.

### Why must the new owner accept?

The owner pays. Otherwise anyone could fill a stranger's storage, or make them responsible for a file, by giving it to them.

### Could the files be encrypted so that the provider can't read them?

Then each client encrypts its chunks with its own key, and the same content no longer looks the same: chunks can't be shared between people. One way out is to derive the key from the content, but that brings back the probing. Sharing also gets harder, because the file's key must be encrypted for every person who gets access.
