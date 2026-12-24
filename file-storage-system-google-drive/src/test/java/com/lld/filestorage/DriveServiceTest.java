package com.lld.filestorage;

import com.lld.filestorage.access.Role;
import com.lld.filestorage.access.ShareLink;
import com.lld.filestorage.chunk.ChunkHash;
import com.lld.filestorage.chunk.ChunkStore;
import com.lld.filestorage.chunk.Chunker;
import com.lld.filestorage.chunk.FixedSizeChunker;
import com.lld.filestorage.client.DriveClient;
import com.lld.filestorage.drive.DriveService;
import com.lld.filestorage.drive.DriveSettings;
import com.lld.filestorage.drive.Entry;
import com.lld.filestorage.drive.StorageItem;
import com.lld.filestorage.drive.User;
import com.lld.filestorage.node.FileVersion;
import com.lld.filestorage.quota.QuotaLedger;
import com.lld.filestorage.support.MutableClock;
import com.lld.filestorage.sync.ChangePage;
import com.lld.filestorage.sync.ChangeView;
import com.lld.filestorage.upload.ChunkRef;
import com.lld.filestorage.upload.UploadPlan;
import com.lld.filestorage.upload.UploadResult;
import com.lld.filestorage.upload.UploadResult.Outcome;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.SplittableRandom;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static com.lld.filestorage.sync.ChangeKind.MOVED;
import static com.lld.filestorage.sync.ChangeKind.RENAMED;
import static com.lld.filestorage.sync.ChangeKind.RESTORED;
import static com.lld.filestorage.sync.ChangeKind.SHARED;
import static com.lld.filestorage.sync.ChangeKind.TRASHED;
import static com.lld.filestorage.sync.ChangeKind.UNSHARED;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.entry;
import static org.assertj.core.api.Assertions.tuple;

class DriveServiceTest {

    private static final Chunker CHUNKER = new FixedSizeChunker(4);
    private static final Instant START = Instant.parse("2026-11-27T10:00:00Z");

    private final MutableClock clock = new MutableClock(START);
    private DriveService drive;
    private User alice;
    private User bob;
    private User carol;

    @BeforeEach
    void startDrive() {
        startDrive(DriveSettings.defaults());
    }

    // ------------------------------------------------------------------ uploads and deduplication

    @Test
    @DisplayName("An upload sends only the chunks the drive lacks, counts a repeated chunk once, and downloads exactly as uploaded")
    void uploadingSendsOnlyTheChunksTheDriveLacks() {
        // Given
        DriveClient laptop = client(alice);
        byte[] content = bytes("abcdWXYZabcdabcd!");

        // When
        UploadResult result = laptop.upload(alice.rootFolderId(), "notes.txt", content);

        // Then
        assertThat(result.outcome()).isEqualTo(Outcome.CREATED);
        assertThat(result.version()).isEqualTo(1);
        assertThat(laptop.bytesSent()).as("abcd, WXYZ and ! once each").isEqualTo(9);
        assertThat(drive.download(alice.id(), result.fileId())).isEqualTo(content);
        assertThat(drive.storageStats()).isEqualTo(new ChunkStore.Stats(3, 9));
        assertThat(drive.usage(alice.id()).used()).as("charged for the file's full size").isEqualTo(17);
        assertThat(drive.list(alice.id(), alice.rootFolderId()))
                .extracting(Entry::name, Entry::size)
                .containsExactly(tuple("notes.txt", 17L));
        assertThat(drive.check()).isEmpty();
    }

    @Test
    @DisplayName("Content two people upload is stored once, yet each must send it and each pays for it, so nobody learns what others store")
    void contentTwoPeopleUploadIsStoredOnceButSentByEach() {
        // Given
        client(alice).upload(alice.rootFolderId(), "song.mp3", bytes("lalalalaLALA"));
        String backup = drive.createFolder(alice.id(), alice.rootFolderId(), "Backup");
        DriveClient bobsLaptop = client(bob);
        DriveClient alicesPhone = client(alice);

        // When
        bobsLaptop.upload(bob.rootFolderId(), "song.mp3", bytes("lalalalaLALA"));
        alicesPhone.upload(backup, "song.mp3", bytes("lalalalaLALA"));

        // Then
        assertThat(bobsLaptop.bytesSent()).as("Bob must prove he has the bytes").isEqualTo(8);
        assertThat(alicesPhone.bytesSent()).as("Alice sent them before, from any device").isZero();
        assertThat(drive.storageStats()).isEqualTo(new ChunkStore.Stats(2, 8));
        assertThat(drive.usage(alice.id()).used()).isEqualTo(24);
        assertThat(drive.usage(bob.id()).used()).isEqualTo(12);
        assertThat(drive.check()).isEmpty();
    }

    @Test
    @DisplayName("Saving an edit sends only the chunks that changed, even when someone else made the earlier version, and the owner pays")
    void savingAnEditSendsOnlyTheChangedChunks() {
        // Given
        UploadResult first = client(alice).upload(alice.rootFolderId(), "plan.txt", bytes("aaaabbbbccccdddd"));
        drive.share(alice.id(), first.fileId(), bob.id(), Role.EDITOR);
        DriveClient bobsLaptop = client(bob);

        // When
        UploadResult second = bobsLaptop.update(first.fileId(), 1, bytes("aaaabbbbXXXXdddd"));

        // Then
        assertThat(second.outcome()).isEqualTo(Outcome.NEW_VERSION);
        assertThat(second.version()).isEqualTo(2);
        assertThat(bobsLaptop.bytesSent()).isEqualTo(4);
        assertThat(text(alice, first.fileId())).isEqualTo("aaaabbbbXXXXdddd");
        assertThat(new String(drive.download(alice.id(), first.fileId(), 1), UTF_8)).isEqualTo("aaaabbbbccccdddd");
        assertThat(drive.versions(bob.id(), first.fileId()))
                .extracting(FileVersion::authorId)
                .containsExactly(alice.id(), bob.id());
        assertThat(drive.usage(alice.id()).used()).as("the owner pays for both versions").isEqualTo(32);
        assertThat(drive.usage(bob.id()).used()).isZero();
        assertThat(drive.check()).isEmpty();
    }

    @Test
    @DisplayName("An upload accepts only the chunks it declared, at their declared sizes, and commits only once all of them have arrived")
    void anUploadAcceptsOnlyTheChunksItDeclared() {
        // Given
        byte[] hello = bytes("hello");
        byte[] world = bytes("world");
        byte[] other = bytes("other!");
        UploadPlan plan = drive.startUpload(alice.id(), alice.rootFolderId(), "greeting.txt",
                List.of(ref(hello), ref(world)));
        drive.uploadChunk(alice.id(), plan.sessionId(), hello);
        drive.uploadChunk(alice.id(), plan.sessionId(), hello);

        // When / Then
        assertThatThrownBy(() -> drive.uploadChunk(alice.id(), plan.sessionId(), other))
                .hasMessage("This chunk is not part of this upload");
        assertThatThrownBy(() -> drive.commit(alice.id(), plan.sessionId())).hasMessage("1 chunk is still missing");
        assertThatThrownBy(() -> drive.uploadChunk(bob.id(), plan.sessionId(), world)).hasMessage("Upload not found");
        drive.uploadChunk(alice.id(), plan.sessionId(), world);
        assertThat(drive.commit(alice.id(), plan.sessionId()).outcome()).isEqualTo(Outcome.CREATED);
        UploadPlan lying = drive.startUpload(alice.id(), alice.rootFolderId(), "short.txt",
                List.of(new ChunkRef(ChunkHash.of(other), 3)));
        assertThatThrownBy(() -> drive.uploadChunk(alice.id(), lying.sessionId(), other))
                .hasMessage("Chunk sizes do not match their contents");
        assertThatThrownBy(() -> drive.startUpload(alice.id(), alice.rootFolderId(), "short.txt",
                List.of(new ChunkRef(ChunkHash.of(hello), 3))))
                .as("a chunk Alice sent before is checked against the stored one")
                .hasMessage("Chunk sizes do not match their contents");
        assertThatThrownBy(() -> drive.startUpload(alice.id(), alice.rootFolderId(), "huge.bin",
                List.of(new ChunkRef(ChunkHash.of(hello), 5 << 20))))
                .hasMessage("A chunk can have at most 4194304 bytes");
        assertThat(drive.usage(alice.id())).isEqualTo(new QuotaLedger.Usage(1_000_000, 10, 3));
        assertThat(drive.check()).isEmpty();
    }

    @Test
    @DisplayName("A commit retried many times at once returns one result and saves the file once")
    void aCommitRetriedManyTimesAtOnceSavesTheFileOnce() {
        // Given
        byte[] content = bytes("once");
        UploadPlan plan = drive.startUpload(alice.id(), alice.rootFolderId(), "once.txt", List.of(ref(content)));
        drive.uploadChunk(alice.id(), plan.sessionId(), content);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<UploadResult>> commits;

        // When
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            commits = IntStream.range(0, 10).mapToObj(i -> pool.submit(() -> {
                start.await();
                return drive.commit(alice.id(), plan.sessionId());
            })).toList();
            start.countDown();
        }

        // Then
        assertThat(commits.stream().map(Future::resultNow).distinct()).hasSize(1);
        assertThat(drive.list(alice.id(), alice.rootFolderId())).extracting(Entry::name).containsExactly("once.txt");
        assertThat(drive.usage(alice.id())).isEqualTo(new QuotaLedger.Usage(1_000_000, 4, 0));
        assertThatThrownBy(() -> drive.uploadChunk(alice.id(), plan.sessionId(), content))
                .hasMessage("This upload is already finished");
        assertThatThrownBy(() -> drive.cancelUpload(alice.id(), plan.sessionId()))
                .hasMessage("This upload is already finished");
        assertThat(drive.check()).isEmpty();
    }

    @Test
    @DisplayName("A device that lost its connection resumes its upload and sends only the chunks still missing")
    void anInterruptedUploadResumesWhereItStopped() {
        // Given
        byte[] a = bytes("aaaa");
        byte[] b = bytes("bbbb");
        byte[] c = bytes("cccc");
        UploadPlan plan = drive.startUpload(alice.id(), alice.rootFolderId(), "video.mp4",
                List.of(ref(a), ref(b), ref(c)));
        drive.uploadChunk(alice.id(), plan.sessionId(), a);
        clock.advance(Duration.ofHours(3));

        // When
        UploadPlan resumed = drive.resume(alice.id(), plan.sessionId());
        drive.uploadChunk(alice.id(), plan.sessionId(), b);
        drive.uploadChunk(alice.id(), plan.sessionId(), c);
        UploadResult result = drive.commit(alice.id(), plan.sessionId());

        // Then
        assertThat(plan.missing()).containsExactly(ChunkHash.of(a), ChunkHash.of(b), ChunkHash.of(c));
        assertThat(resumed.missing()).containsExactly(ChunkHash.of(b), ChunkHash.of(c));
        assertThat(text(alice, result.fileId())).isEqualTo("aaaabbbbcccc");
        assertThat(drive.check()).isEmpty();
    }

    @Test
    @DisplayName("A cancelled or expired upload gives back its reserved storage, and the chunks it brought are deleted after the grace period")
    void abandonedUploadsGiveEverythingBack() {
        // Given
        byte[] a = bytes("aaaa");
        byte[] b = bytes("bbbb");
        UploadPlan cancelled = drive.startUpload(alice.id(), alice.rootFolderId(), "a.bin", List.of(ref(a)));
        drive.uploadChunk(alice.id(), cancelled.sessionId(), a);
        UploadPlan forgotten = drive.startUpload(alice.id(), alice.rootFolderId(), "b.bin", List.of(ref(b)));
        drive.uploadChunk(alice.id(), forgotten.sessionId(), b);

        // When
        drive.cancelUpload(alice.id(), cancelled.sessionId());
        drive.cancelUpload(alice.id(), cancelled.sessionId());
        Throwable commitCancelled = catchThrowable(() -> drive.commit(alice.id(), cancelled.sessionId()));
        clock.advance(Duration.ofHours(24));
        Throwable resumeForgotten = catchThrowable(() -> drive.resume(alice.id(), forgotten.sessionId()));
        int expired = drive.expireUploads();
        int collectedAtOnce = drive.collectGarbage();
        clock.advance(Duration.ofHours(24));
        int collectedLater = drive.collectGarbage();

        // Then
        assertThat(commitCancelled).hasMessage("This upload was cancelled");
        assertThat(resumeForgotten).hasMessage("This upload has expired; please start again");
        assertThat(expired).isEqualTo(1);
        assertThat(drive.usage(alice.id())).isEqualTo(new QuotaLedger.Usage(1_000_000, 0, 0));
        assertThat(collectedAtOnce).as("only the cancelled upload's chunk has been unused for a day").isEqualTo(1);
        assertThat(collectedLater).isEqualTo(1);
        assertThat(drive.storageStats()).isEqualTo(new ChunkStore.Stats(0, 0));
        assertThatThrownBy(() -> drive.commit(alice.id(), forgotten.sessionId())).hasMessage("Upload not found");
        assertThat(drive.check()).isEmpty();
    }

    @Test
    @DisplayName("Storage is reserved when an upload starts, so twenty uploads at the same moment never overfill it")
    void uploadsAtTheSameMomentNeverOverfillStorage() {
        // Given
        User dana = drive.createUser("Dana", 100);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<UploadResult>> uploads;

        // When
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            uploads = IntStream.range(0, 20).mapToObj(i -> pool.submit(() -> {
                start.await();
                return client(dana).upload(dana.rootFolderId(), "photo" + i + ".jpg", bytes("%04d".formatted(i).repeat(5)));
            })).toList();
            start.countDown();
        }

        // Then
        assertThat(uploads).filteredOn(upload -> upload.state() == Future.State.SUCCESS).hasSize(5);
        assertThat(uploads).filteredOn(upload -> upload.state() == Future.State.FAILED)
                .extracting(upload -> upload.exceptionNow().getMessage())
                .containsOnly("Your storage is full: this needs 20 bytes and 0 are free");
        assertThat(drive.usage(dana.id())).isEqualTo(new QuotaLedger.Usage(100, 100, 0));
        assertThat(drive.list(dana.id(), dana.rootFolderId())).hasSize(5);
        assertThat(drive.check()).isEmpty();
    }

    // ------------------------------------------------------------------ versions and conflicts

    @Test
    @DisplayName("Every kept version counts against storage, and pruning the oldest version gives its storage back")
    void everyKeptVersionCountsAgainstStorage() {
        // Given
        startDrive(DriveSettings.defaults().withKeepVersions(2));
        UploadResult log = upload(alice, alice.rootFolderId(), "log.txt", "v1v1");

        // When
        update(alice, log.fileId(), 1, "v2v2v2");
        update(alice, log.fileId(), 2, "v3v3v3v3");

        // Then
        assertThat(drive.versions(alice.id(), log.fileId())).extracting(FileVersion::number).containsExactly(2, 3);
        assertThat(drive.usage(alice.id()).used()).isEqualTo(6 + 8);
        assertThatThrownBy(() -> drive.download(alice.id(), log.fileId(), 1)).hasMessage("Version 1 not found");
        assertThat(drive.check()).isEmpty();
    }

    @Test
    @DisplayName("An edit made from an older version is saved beside the file as a conflicted copy, so neither edit is lost")
    void aStaleEditBecomesAConflictedCopy() {
        // Given
        UploadResult plan = upload(alice, alice.rootFolderId(), "plan.txt", "first draft");
        drive.share(alice.id(), plan.fileId(), bob.id(), Role.EDITOR);
        update(alice, plan.fileId(), 1, "alice's edit");

        // When
        UploadResult bobs = update(bob, plan.fileId(), 1, "bob's edit");
        UploadResult same = update(bob, plan.fileId(), 1, "alice's edit");

        // Then
        assertThat(bobs.outcome()).isEqualTo(Outcome.CONFLICTED_COPY);
        assertThat(bobs.name()).isEqualTo("plan (conflicted copy 2026-11-27 Bob).txt");
        assertThat(same.outcome()).as("both made the same change: nothing to save").isEqualTo(Outcome.UNCHANGED);
        assertThat(text(alice, plan.fileId())).isEqualTo("alice's edit");
        assertThat(text(bob, bobs.fileId())).as("Bob can open the copy, as he could the file").isEqualTo("bob's edit");
        assertThat(drive.list(alice.id(), alice.rootFolderId()))
                .extracting(Entry::name, Entry::ownerId)
                .containsExactly(tuple("plan (conflicted copy 2026-11-27 Bob).txt", alice.id()),
                        tuple("plan.txt", alice.id()));
        assertThat(drive.usage(alice.id())).as("the copy is the owner's").isEqualTo(new QuotaLedger.Usage(1_000_000, 33, 0));
        assertThat(drive.check()).isEmpty();
    }

    @Test
    @DisplayName("An edit made from a version so old it was pruned still saves, as a conflicted copy")
    void anEditFromAPrunedVersionStillSaves() {
        // Given
        startDrive(DriveSettings.defaults().withKeepVersions(2));
        UploadResult doc = upload(alice, alice.rootFolderId(), "doc.txt", "one");
        update(alice, doc.fileId(), 1, "two");
        update(alice, doc.fileId(), 2, "three");

        // When
        UploadResult offline = update(alice, doc.fileId(), 1, "offline edit");

        // Then
        assertThat(offline.outcome()).isEqualTo(Outcome.CONFLICTED_COPY);
        assertThat(offline.name()).isEqualTo("doc (conflicted copy 2026-11-27 Alice).txt");
        assertThatThrownBy(() -> update(alice, doc.fileId(), 9, "from the future")).hasMessage("Version 9 not found");
        assertThat(drive.usage(alice.id()).reserved()).isZero();
        assertThat(drive.check()).isEmpty();
    }

    @Test
    @DisplayName("Restoring an old version adds it as the newest without copying bytes, and restoring what is already current changes nothing")
    void restoringAnOldVersionMakesItTheNewest() {
        // Given
        UploadResult essay = upload(alice, alice.rootFolderId(), "essay.txt", "good");
        update(alice, essay.fileId(), 1, "worse");
        ChunkStore.Stats before = drive.storageStats();

        // When
        UploadResult restored = drive.restoreVersion(alice.id(), essay.fileId(), 1);
        UploadResult again = drive.restoreVersion(alice.id(), essay.fileId(), 1);

        // Then
        assertThat(restored).isEqualTo(new UploadResult(essay.fileId(), "essay.txt", 3, Outcome.NEW_VERSION));
        assertThat(again).isEqualTo(new UploadResult(essay.fileId(), "essay.txt", 3, Outcome.UNCHANGED));
        assertThat(text(alice, essay.fileId())).isEqualTo("good");
        assertThat(drive.storageStats()).isEqualTo(before);
        assertThat(drive.usage(alice.id()).used()).isEqualTo(4 + 5 + 4);
        assertThatThrownBy(() -> drive.restoreVersion(alice.id(), essay.fileId(), 7)).hasMessage("Version 7 not found");
        assertThat(drive.check()).isEmpty();
    }

    // ------------------------------------------------------------------ names and listings

    @Test
    @DisplayName("Saving under a taken name keeps both files and numbers the new one; names match ignoring case and Unicode form")
    void aTakenNameGetsANumber() {
        // Given
        UploadResult report = upload(alice, alice.rootFolderId(), "Report.txt", "one");
        upload(alice, alice.rootFolderId(), "Résumé.txt", "cv");

        // When
        UploadResult second = upload(alice, alice.rootFolderId(), "report.TXT", "two");
        UploadResult decomposed = upload(alice, alice.rootFolderId(), "Résumé.txt", "cv 2");

        // Then
        assertThat(second.name()).isEqualTo("report (1).TXT");
        assertThat(decomposed.name()).as("stored in NFC").isEqualTo("Résumé (1).txt");
        assertThatThrownBy(() -> drive.createFolder(alice.id(), alice.rootFolderId(), "REPORT.txt"))
                .hasMessage("A file or folder named REPORT.txt already exists here");
        assertThatCode(() -> drive.rename(alice.id(), report.fileId(), "REPORT.TXT")).doesNotThrowAnyException();
        assertThatThrownBy(() -> drive.rename(alice.id(), second.fileId(), "report.txt"))
                .hasMessage("A file or folder named report.txt already exists here");
        assertThat(drive.check()).isEmpty();
    }

    @Test
    @DisplayName("A name cannot be empty, contain '/', be '.' or '..', or run past 255 characters, and My Drive cannot be renamed")
    void namesAreChecked() {
        // When / Then
        assertThatThrownBy(() -> drive.createFolder(alice.id(), alice.rootFolderId(), " "))
                .hasMessage("A name cannot be empty");
        assertThatThrownBy(() -> drive.createFolder(alice.id(), alice.rootFolderId(), "a/b"))
                .hasMessage("A name cannot contain '/'");
        assertThatThrownBy(() -> drive.createFolder(alice.id(), alice.rootFolderId(), ".."))
                .hasMessage("A name cannot be '.' or '..'");
        assertThatThrownBy(() -> drive.createFolder(alice.id(), alice.rootFolderId(), "x".repeat(256)))
                .hasMessage("A name can have at most 255 characters");
        assertThatCode(() -> drive.createFolder(alice.id(), alice.rootFolderId(), "x".repeat(255)))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> drive.rename(alice.id(), alice.rootFolderId(), "Mine"))
                .hasMessage("My Drive itself cannot be changed or shared");
    }

    @Test
    @DisplayName("A listing shows folders first, then files by name ignoring case, and leaves out what is in the trash")
    void listingsShowFoldersFirstThenNames() {
        // Given
        upload(alice, alice.rootFolderId(), "b.txt", "b");
        upload(alice, alice.rootFolderId(), "A.txt", "a");
        drive.createFolder(alice.id(), alice.rootFolderId(), "zeta");
        drive.createFolder(alice.id(), alice.rootFolderId(), "Alpha");
        UploadResult old = upload(alice, alice.rootFolderId(), "old.txt", "o");
        drive.moveToTrash(alice.id(), old.fileId());

        // When
        List<Entry> entries = drive.list(alice.id(), alice.rootFolderId());

        // Then
        assertThat(entries).extracting(Entry::name, Entry::folder).containsExactly(
                tuple("Alpha", true), tuple("zeta", true), tuple("A.txt", false), tuple("b.txt", false));
        assertThat(entries).allSatisfy(item -> assertThat(item.role()).isEqualTo(Role.OWNER));
    }

    // ------------------------------------------------------------------ access and sharing

    @Test
    @DisplayName("Sharing a folder gives access to everything inside it, the strongest grant on the way up wins, and outsiders see nothing at all")
    void accessIsInheritedFromFolders() {
        // Given
        String team = drive.createFolder(alice.id(), alice.rootFolderId(), "Team");
        String drafts = drive.createFolder(alice.id(), team, "Drafts");
        UploadResult brief = upload(alice, team, "brief.txt", "brief");
        UploadResult draft = upload(alice, drafts, "draft.txt", "draft");

        // When
        drive.share(alice.id(), team, bob.id(), Role.VIEWER);
        drive.share(alice.id(), drafts, bob.id(), Role.EDITOR);

        // Then
        assertThat(drive.roleOf(bob.id(), brief.fileId())).contains(Role.VIEWER);
        assertThat(drive.roleOf(bob.id(), draft.fileId())).contains(Role.EDITOR);
        assertThat(drive.whoHasAccess(bob.id(), draft.fileId()))
                .containsExactly(entry(alice.id(), Role.OWNER), entry(bob.id(), Role.EDITOR));
        assertThat(drive.sharedWithMe(bob.id())).extracting(Entry::name).containsExactly("Drafts", "Team");
        assertThat(drive.path(bob.id(), draft.fileId())).as("Bob cannot see Alice's My Drive").isEqualTo("/Team/Drafts/draft.txt");
        assertThat(drive.path(alice.id(), draft.fileId())).isEqualTo("/My Drive/Team/Drafts/draft.txt");
        assertThatCode(() -> drive.rename(bob.id(), draft.fileId(), "draft 2.txt")).doesNotThrowAnyException();
        assertThatThrownBy(() -> drive.rename(bob.id(), brief.fileId(), "mine.txt"))
                .hasMessage("You need edit access to do this");
        assertThatThrownBy(() -> drive.startUpload(bob.id(), team, "extra.txt", List.of()))
                .hasMessage("You need edit access to do this");
        assertThatThrownBy(() -> drive.download(carol.id(), brief.fileId())).hasMessage("Item not found");
        assertThatThrownBy(() -> drive.download(carol.id(), "N999")).as("same answer as for an item that exists")
                .hasMessage("Item not found");
    }

    @Test
    @DisplayName("Removing a direct grant leaves access inherited from a folder above, and anyone can remove their own access")
    void removingAGrantLeavesInheritedAccess() {
        // Given
        String team = drive.createFolder(alice.id(), alice.rootFolderId(), "Team");
        UploadResult brief = upload(alice, team, "brief.txt", "brief");
        drive.share(alice.id(), team, bob.id(), Role.VIEWER);
        drive.share(alice.id(), brief.fileId(), bob.id(), Role.EDITOR);
        drive.share(alice.id(), team, carol.id(), Role.VIEWER);

        // When
        drive.unshare(alice.id(), brief.fileId(), bob.id());
        drive.unshare(carol.id(), team, carol.id());

        // Then
        assertThat(drive.roleOf(bob.id(), brief.fileId())).contains(Role.VIEWER);
        assertThat(drive.roleOf(carol.id(), brief.fileId())).isEmpty();
        assertThatThrownBy(() -> drive.unshare(bob.id(), team, alice.id()))
                .hasMessage("You need edit access to do this");
    }

    @Test
    @DisplayName("Moving an item takes away the access it inherited from its old folder, gives it the new folder's, and tells the devices involved")
    void movingChangesInheritedAccess() {
        // Given
        String team = drive.createFolder(alice.id(), alice.rootFolderId(), "Team");
        String board = drive.createFolder(alice.id(), alice.rootFolderId(), "Board");
        drive.share(alice.id(), team, bob.id(), Role.VIEWER);
        drive.share(alice.id(), board, carol.id(), Role.VIEWER);
        UploadResult salaries = upload(alice, team, "salaries.txt", "secret");
        long cursor = drive.latestCursor();

        // When
        drive.move(alice.id(), salaries.fileId(), board);

        // Then
        assertThat(drive.roleOf(bob.id(), salaries.fileId())).isEmpty();
        assertThat(drive.roleOf(carol.id(), salaries.fileId())).contains(Role.VIEWER);
        assertThat(drive.changes(bob.id(), cursor, 10).changes())
                .extracting(ChangeView::nodeId, ChangeView::kind, ChangeView::visible)
                .containsExactly(tuple(salaries.fileId(), MOVED, false));
        assertThat(drive.changes(carol.id(), cursor, 10).changes())
                .extracting(ChangeView::nodeId, ChangeView::kind, ChangeView::visible)
                .containsExactly(tuple(salaries.fileId(), MOVED, true));
    }

    @Test
    @DisplayName("Editors can share but viewers cannot, sharing never hands over ownership, and My Drive itself is never shared")
    void editorsShareViewersDoNot() {
        // Given
        UploadResult doc = upload(alice, alice.rootFolderId(), "doc.txt", "doc");
        User dana = drive.createUser("Dana", 1_000);
        drive.share(alice.id(), doc.fileId(), bob.id(), Role.EDITOR);
        drive.share(alice.id(), doc.fileId(), carol.id(), Role.VIEWER);

        // When
        drive.share(bob.id(), doc.fileId(), dana.id(), Role.EDITOR);

        // Then
        assertThat(drive.roleOf(dana.id(), doc.fileId())).contains(Role.EDITOR);
        assertThatThrownBy(() -> drive.share(carol.id(), doc.fileId(), dana.id(), Role.VIEWER))
                .hasMessage("You need edit access to do this");
        assertThatThrownBy(() -> drive.share(alice.id(), doc.fileId(), bob.id(), Role.OWNER))
                .hasMessage("To give ownership, offer it to them");
        assertThatThrownBy(() -> drive.share(bob.id(), doc.fileId(), alice.id(), Role.VIEWER))
                .hasMessage("The owner already has full access");
        assertThatThrownBy(() -> drive.share(alice.id(), alice.rootFolderId(), bob.id(), Role.VIEWER))
                .hasMessage("My Drive itself cannot be changed or shared");
        assertThatThrownBy(() -> drive.share(alice.id(), doc.fileId(), "U99", Role.VIEWER))
                .hasMessage("Unknown user U99");
    }

    @Test
    @DisplayName("Ownership moves only when the new owner accepts and has room; from then on they pay, and the old owner keeps edit access")
    void ownershipMovesOnlyWhenAccepted() {
        // Given
        UploadResult video = upload(alice, alice.rootFolderId(), "video.mp4", "0123456789");
        User dana = drive.createUser("Dana", 5);
        drive.share(alice.id(), video.fileId(), bob.id(), Role.VIEWER);
        drive.share(alice.id(), video.fileId(), dana.id(), Role.VIEWER);

        // When
        Throwable notShared = catchThrowable(() -> drive.offerOwnership(alice.id(), video.fileId(), carol.id()));
        drive.offerOwnership(alice.id(), video.fileId(), dana.id());
        Throwable noRoom = catchThrowable(() -> drive.acceptOwnership(dana.id(), video.fileId()));
        drive.offerOwnership(alice.id(), video.fileId(), bob.id());
        Throwable replaced = catchThrowable(() -> drive.acceptOwnership(dana.id(), video.fileId()));
        drive.acceptOwnership(bob.id(), video.fileId());

        // Then
        assertThat(notShared).hasMessage("Share this item with them first");
        assertThat(noRoom).hasMessage("Your storage is full: this needs 10 bytes and 5 are free");
        assertThat(replaced).as("a newer offer replaces the old one").hasMessage("You have not been offered this item");
        assertThat(drive.whoHasAccess(alice.id(), video.fileId())).containsExactly(
                entry(bob.id(), Role.OWNER), entry(alice.id(), Role.EDITOR), entry(dana.id(), Role.VIEWER));
        assertThat(drive.usage(alice.id()).used()).isZero();
        assertThat(drive.usage(bob.id()).used()).isEqualTo(10);
        assertThatThrownBy(() -> drive.offerOwnership(alice.id(), video.fileId(), carol.id()))
                .hasMessage("Only the owner can do this");
        assertThatThrownBy(() -> drive.moveToTrash(alice.id(), video.fileId()))
                .hasMessage("Only the owner can move this to the trash");
        assertThat(drive.check()).isEmpty();
    }

    @Test
    @DisplayName("Removing someone's access withdraws an ownership offer, so sharing with them again does not revive it")
    void removingAccessWithdrawsAnOwnershipOffer() {
        UploadResult doc = upload(alice, alice.rootFolderId(), "doc.txt", "doc");
        drive.share(alice.id(), doc.fileId(), bob.id(), Role.VIEWER);
        drive.offerOwnership(alice.id(), doc.fileId(), bob.id());

        drive.unshare(alice.id(), doc.fileId(), bob.id());
        drive.share(alice.id(), doc.fileId(), bob.id(), Role.VIEWER);

        assertThatThrownBy(() -> drive.acceptOwnership(bob.id(), doc.fileId()))
                .hasMessage("You have not been offered this item");
        assertThat(drive.roleOf(alice.id(), doc.fileId())).contains(Role.OWNER);
    }

    @Test
    @DisplayName("A link lets anyone download what it covers until it is replaced or removed, and joining with it adds a grant everyone can see")
    void linksGiveAccessUntilRemoved() {
        // Given
        String photos = drive.createFolder(alice.id(), alice.rootFolderId(), "Photos");
        UploadResult beach = upload(alice, photos, "beach.jpg", "sand");
        UploadResult diary = upload(alice, alice.rootFolderId(), "diary.txt", "private");
        drive.share(alice.id(), photos, bob.id(), Role.EDITOR);
        ShareLink first = drive.createLink(alice.id(), photos, Role.VIEWER);

        // When
        byte[] anonymous = drive.downloadWithLink(first.token(), beach.fileId());
        Throwable outside = catchThrowable(() -> drive.downloadWithLink(first.token(), diary.fileId()));
        Entry carols = drive.joinWithLink(carol.id(), first.token());
        Entry bobs = drive.joinWithLink(bob.id(), first.token());
        ShareLink second = drive.createLink(alice.id(), photos, Role.VIEWER);
        byte[] withSecond = drive.downloadWithLink(second.token(), beach.fileId());
        drive.removeLink(alice.id(), photos);

        // Then
        assertThat(new String(anonymous, UTF_8)).isEqualTo("sand");
        assertThat(outside).as("only what the link covers").hasMessage("Item not found");
        assertThat(new String(withSecond, UTF_8)).isEqualTo("sand");
        assertThat(second.token()).hasSize(22).isNotEqualTo(first.token());
        assertThat(carols.role()).isEqualTo(Role.VIEWER);
        assertThat(bobs.role()).as("a link never lowers access").isEqualTo(Role.EDITOR);
        assertThat(drive.whoHasAccess(alice.id(), photos)).containsEntry(carol.id(), Role.VIEWER);
        assertThatThrownBy(() -> drive.downloadWithLink(first.token(), beach.fileId())).hasMessage("Item not found");
        assertThatThrownBy(() -> drive.downloadWithLink(second.token(), beach.fileId())).hasMessage("Item not found");
        assertThatThrownBy(() -> drive.joinWithLink(carol.id(), second.token())).hasMessage("Item not found");
        assertThatThrownBy(() -> drive.createLink(alice.id(), photos, Role.OWNER))
                .hasMessage("A link can give view or edit access only");
        assertThat(drive.check()).isEmpty();
    }

    // ------------------------------------------------------------------ moving and copying

    @Test
    @DisplayName("A folder cannot move into itself or anything inside it, only folders hold items, and a move never takes a used name")
    void aFolderCannotMoveIntoItself() {
        // Given
        String a = drive.createFolder(alice.id(), alice.rootFolderId(), "A");
        String b = drive.createFolder(alice.id(), a, "B");
        UploadResult file = upload(alice, b, "f.txt", "f");
        drive.createFolder(alice.id(), alice.rootFolderId(), "b");

        // When / Then
        assertThatThrownBy(() -> drive.move(alice.id(), a, a))
                .hasMessage("You cannot move a folder into itself or one of its subfolders");
        assertThatThrownBy(() -> drive.move(alice.id(), a, b))
                .hasMessage("You cannot move a folder into itself or one of its subfolders");
        assertThatThrownBy(() -> drive.move(alice.id(), a, file.fileId())).hasMessage("Only folders can contain items");
        assertThatThrownBy(() -> drive.move(alice.id(), alice.rootFolderId(), a))
                .hasMessage("My Drive itself cannot be changed or shared");
        assertThatThrownBy(() -> drive.move(alice.id(), b, alice.rootFolderId()))
                .hasMessage("A file or folder named B already exists here");
        assertThat(drive.check()).isEmpty();
    }

    @Test
    @DisplayName("Two people moving two folders into each other at the same moment never create a cycle")
    void crossingMovesNeverMakeACycle() {
        // Given
        String shared = drive.createFolder(alice.id(), alice.rootFolderId(), "Shared");
        drive.share(alice.id(), shared, bob.id(), Role.EDITOR);
        List<String[]> pairs = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            pairs.add(new String[] {drive.createFolder(alice.id(), shared, "x" + i), drive.createFolder(alice.id(), shared, "y" + i)});
        }
        AtomicInteger moved = new AtomicInteger();
        List<String> refusals = new CopyOnWriteArrayList<>();

        // When
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (String[] pair : pairs) {
                pool.submit(() -> attempt(() -> drive.move(alice.id(), pair[0], pair[1]), moved, refusals));
                pool.submit(() -> attempt(() -> drive.move(bob.id(), pair[1], pair[0]), moved, refusals));
            }
        }

        // Then
        assertThat(moved.get()).as("exactly one move of each pair").isEqualTo(100);
        assertThat(refusals).hasSize(100).containsOnly("You cannot move a folder into itself or one of its subfolders");
        assertThat(drive.check()).isEmpty();
    }

    @Test
    @DisplayName("A copy points at the same chunks, so it takes no new space, but the person copying pays for it")
    void aCopySharesChunksButIsChargedToTheCopier() {
        // Given
        UploadResult photo = upload(alice, alice.rootFolderId(), "photo.jpg", "pixelsxx");
        drive.share(alice.id(), photo.fileId(), bob.id(), Role.VIEWER);
        ChunkStore.Stats before = drive.storageStats();

        // When
        String copy = drive.copy(bob.id(), photo.fileId(), bob.rootFolderId());
        ChunkStore.Stats afterCopy = drive.storageStats();
        update(bob, copy, 1, "pixelsyy");

        // Then
        assertThat(afterCopy).isEqualTo(before);
        assertThat(drive.storageStats().chunks()).as("only the edited chunk is new").isEqualTo(before.chunks() + 1);
        assertThat(drive.list(bob.id(), bob.rootFolderId()))
                .extracting(Entry::name, Entry::ownerId, Entry::version)
                .containsExactly(tuple("Copy of photo.jpg", bob.id(), 2));
        assertThat(text(alice, photo.fileId())).isEqualTo("pixelsxx");
        assertThat(drive.usage(bob.id()).used()).isEqualTo(16);
        assertThatThrownBy(() -> drive.copy(alice.id(), alice.rootFolderId(), alice.rootFolderId()))
                .hasMessage("This is a folder, not a file");
        assertThat(drive.check()).isEmpty();
    }

    // ------------------------------------------------------------------ trash

    @Test
    @DisplayName("Trashing a folder hides everything inside it until it is restored, and only the owner can trash or restore it")
    void trashingAFolderHidesEverythingInside() {
        // Given
        String team = drive.createFolder(alice.id(), alice.rootFolderId(), "Team");
        UploadResult brief = upload(alice, team, "brief.txt", "brief");
        drive.share(alice.id(), team, bob.id(), Role.EDITOR);

        // When
        Throwable byEditor = catchThrowable(() -> drive.moveToTrash(bob.id(), team));
        drive.moveToTrash(alice.id(), team);
        Throwable whileTrashed = catchThrowable(() -> drive.download(bob.id(), brief.fileId()));
        Throwable restoreByEditor = catchThrowable(() -> drive.restore(bob.id(), team));
        List<Entry> trash = drive.trashOf(alice.id());
        drive.restore(alice.id(), team);

        // Then
        assertThat(byEditor).hasMessage("Only the owner can move this to the trash");
        assertThat(whileTrashed).hasMessage("This item is in the trash; restore it first");
        assertThat(restoreByEditor).hasMessage("Item not found in your trash");
        assertThat(trash).extracting(Entry::name).containsExactly("Team");
        assertThat(text(bob, brief.fileId())).isEqualTo("brief");
        assertThat(drive.trashOf(alice.id())).isEmpty();
        assertThat(drive.check()).isEmpty();
    }

    @Test
    @DisplayName("Trashing a folder first sends the items other people own inside it back to their own My Drive, so nobody loses their files")
    void othersItemsGoHomeWhenAFolderIsTrashed() {
        // Given
        String team = drive.createFolder(alice.id(), alice.rootFolderId(), "Team");
        drive.share(alice.id(), team, bob.id(), Role.EDITOR);
        UploadResult agenda = upload(alice, team, "agenda.txt", "agenda");
        UploadResult notes = upload(bob, team, "notes.txt", "bob's notes");
        upload(bob, bob.rootFolderId(), "notes.txt", "older notes");

        // When
        drive.moveToTrash(alice.id(), team);
        int purged = drive.emptyTrash(alice.id());

        // Then
        assertThat(purged).isEqualTo(1);
        assertThat(text(bob, notes.fileId())).isEqualTo("bob's notes");
        assertThat(drive.path(bob.id(), notes.fileId())).isEqualTo("/My Drive/notes (1).txt");
        assertThat(drive.roleOf(alice.id(), notes.fileId())).isEmpty();
        assertThatThrownBy(() -> drive.download(alice.id(), agenda.fileId())).hasMessage("Item not found");
        assertThat(drive.usage(alice.id()).used()).isZero();
        assertThat(drive.usage(bob.id()).used()).isEqualTo(11 + 11);
        assertThat(drive.check()).isEmpty();
    }

    @Test
    @DisplayName("A restored item goes back to its folder, or to My Drive when that folder is in the trash too, numbered if its name was taken")
    void aRestoredItemFindsAHome() {
        // Given
        String projects = drive.createFolder(alice.id(), alice.rootFolderId(), "Projects");
        UploadResult plan = upload(alice, projects, "plan.txt", "v1");
        UploadResult todo = upload(alice, alice.rootFolderId(), "todo.txt", "t1");
        drive.moveToTrash(alice.id(), plan.fileId());
        drive.moveToTrash(alice.id(), projects);
        drive.moveToTrash(alice.id(), todo.fileId());
        upload(alice, alice.rootFolderId(), "todo.txt", "t2");

        // When
        drive.restore(alice.id(), plan.fileId());
        drive.restore(alice.id(), todo.fileId());

        // Then
        assertThat(drive.path(alice.id(), plan.fileId())).isEqualTo("/My Drive/plan.txt");
        assertThat(drive.path(alice.id(), todo.fileId())).isEqualTo("/My Drive/todo (1).txt");
        assertThat(drive.trashOf(alice.id())).extracting(Entry::name).containsExactly("Projects");
        assertThatThrownBy(() -> drive.restore(alice.id(), todo.fileId())).hasMessage("Item not found in your trash");
        assertThat(drive.check()).isEmpty();
    }

    @Test
    @DisplayName("The trash empties itself after thirty days: storage comes back at once, and the chunks go after the grace period")
    void theTrashEmptiesItselfAfterThirtyDays() {
        // Given
        UploadResult old = upload(alice, alice.rootFolderId(), "old.txt", "old!");
        UploadResult recent = upload(alice, alice.rootFolderId(), "recent.txt", "new!");
        drive.moveToTrash(alice.id(), old.fileId());
        clock.advance(Duration.ofDays(20));
        drive.moveToTrash(alice.id(), recent.fileId());
        clock.advance(Duration.ofDays(10));

        // When
        int purged = drive.purgeExpiredTrash();
        int collectedAtOnce = drive.collectGarbage();
        clock.advance(Duration.ofHours(24));
        int collectedLater = drive.collectGarbage();

        // Then
        assertThat(purged).isEqualTo(1);
        assertThat(drive.trashOf(alice.id())).extracting(Entry::name).containsExactly("recent.txt");
        assertThat(drive.storageOf(alice.id()))
                .extracting(StorageItem::name, StorageItem::inTrash)
                .containsExactly(tuple("recent.txt", true));
        assertThat(drive.usage(alice.id()).used()).isEqualTo(4);
        assertThat(collectedAtOnce).as("a download that began before the purge can still finish").isZero();
        assertThat(collectedLater).isEqualTo(1);
        assertThat(drive.check()).isEmpty();
    }

    @Test
    @DisplayName("Emptying the trash counts every item in it once, also one trashed before the folder around it")
    void emptyingTheTrashCountsNestedItemsOnce() {
        for (int i = 0; i < 10; i++) {
            String folder = drive.createFolder(alice.id(), alice.rootFolderId(), "Folder " + i);
            UploadResult inside = upload(alice, folder, "inside.txt", "inside");
            drive.moveToTrash(alice.id(), inside.fileId());
            drive.moveToTrash(alice.id(), folder);
        }

        int listed = drive.trashOf(alice.id()).size();
        int purged = drive.emptyTrash(alice.id());

        assertThat(listed).isEqualTo(20);
        assertThat(purged).isEqualTo(20);
        assertThat(drive.check()).isEmpty();
    }

    // ------------------------------------------------------------------ sync and storage

    @Test
    @DisplayName("Trashing or restoring a folder also tells people who were given only a file inside it")
    void trashingAFolderTellsPeopleWhoHaveOnlyAFileInside() {
        String folder = drive.createFolder(alice.id(), alice.rootFolderId(), "Private");
        UploadResult brief = upload(alice, folder, "brief.txt", "brief");
        drive.share(alice.id(), brief.fileId(), bob.id(), Role.VIEWER);
        long start = drive.latestCursor();

        drive.moveToTrash(alice.id(), folder);
        drive.restore(alice.id(), folder);

        assertThat(drive.changes(bob.id(), start, 10).changes())
                .extracting(ChangeView::nodeId, ChangeView::kind, ChangeView::visible)
                .containsExactly(tuple(brief.fileId(), TRASHED, false), tuple(brief.fileId(), RESTORED, true));
    }

    @Test
    @DisplayName("An item already in its owner's trash stays hidden from their devices when the folder around it is trashed")
    void aTrashedItemSentHomeStaysHidden() {
        String team = drive.createFolder(alice.id(), alice.rootFolderId(), "Team");
        drive.share(alice.id(), team, bob.id(), Role.EDITOR);
        UploadResult notes = upload(bob, team, "notes.txt", "notes");
        drive.moveToTrash(bob.id(), notes.fileId());
        long start = drive.latestCursor();

        drive.moveToTrash(alice.id(), team);

        assertThat(drive.changes(bob.id(), start, 10).changes())
                .noneMatch(change -> change.nodeId().equals(notes.fileId()) && change.visible());
        assertThat(drive.trashOf(bob.id())).extracting(Entry::name).containsExactly("notes.txt");
        assertThat(drive.check()).isEmpty();
    }

    @Test
    @DisplayName("Each device pages through the changes that concern its person from its own cursor, including the moment access is lost")
    void devicesCatchUpFromTheirOwnCursor() {
        // Given
        long start = drive.latestCursor();
        UploadResult doc = upload(alice, alice.rootFolderId(), "doc.txt", "doc");
        drive.share(alice.id(), doc.fileId(), bob.id(), Role.VIEWER);
        drive.rename(alice.id(), doc.fileId(), "plan.txt");
        upload(alice, alice.rootFolderId(), "private.txt", "mine");
        drive.unshare(alice.id(), doc.fileId(), bob.id());

        // When
        ChangePage first = drive.changes(bob.id(), start, 2);
        ChangePage second = drive.changes(bob.id(), first.cursor(), 2);
        ChangePage carols = drive.changes(carol.id(), start, 10);

        // Then
        assertThat(first.changes())
                .extracting(ChangeView::kind, ChangeView::visible)
                .containsExactly(tuple(SHARED, true), tuple(RENAMED, true));
        assertThat(first.hasMore()).isTrue();
        assertThat(second.changes())
                .extracting(ChangeView::kind, ChangeView::visible)
                .containsExactly(tuple(UNSHARED, false));
        assertThat(second.hasMore()).isFalse();
        assertThat(second.cursor()).isEqualTo(drive.latestCursor());
        assertThat(carols.changes()).isEmpty();
    }

    @Test
    @DisplayName("The storage view lists every file a person pays for, largest first, even one moved into a folder they cannot open")
    void theStorageViewListsEverythingYouPayFor() {
        // Given
        String team = drive.createFolder(alice.id(), alice.rootFolderId(), "Team");
        String archive = drive.createFolder(alice.id(), alice.rootFolderId(), "Archive");
        drive.share(alice.id(), team, bob.id(), Role.EDITOR);
        UploadResult big = upload(bob, team, "big.bin", "0123456789");
        UploadResult small = upload(bob, bob.rootFolderId(), "small.txt", "hi");

        // When
        drive.move(alice.id(), big.fileId(), archive);

        // Then
        assertThat(drive.path(bob.id(), big.fileId())).as("Bob cannot open Archive").isEqualTo("/big.bin");
        assertThat(drive.storageOf(bob.id())).containsExactly(
                new StorageItem(big.fileId(), "big.bin", 10, 1, false),
                new StorageItem(small.fileId(), "small.txt", 2, 1, false));
        assertThat(drive.usage(bob.id()).used()).isEqualTo(12);
    }

    // ------------------------------------------------------------------ uploads racing other changes

    @Test
    @DisplayName("Access is checked again at commit: an editor who loses access during an upload cannot save into the folder")
    void losingAccessDuringAnUploadStopsTheCommit() {
        // Given
        String team = drive.createFolder(alice.id(), alice.rootFolderId(), "Team");
        drive.share(alice.id(), team, bob.id(), Role.EDITOR);
        byte[] report = bytes("report");
        UploadPlan plan = drive.startUpload(bob.id(), team, "report.txt", List.of(ref(report)));
        drive.uploadChunk(bob.id(), plan.sessionId(), report);

        // When
        drive.unshare(alice.id(), team, bob.id());
        Throwable commit = catchThrowable(() -> drive.commit(bob.id(), plan.sessionId()));
        drive.cancelUpload(bob.id(), plan.sessionId());

        // Then
        assertThat(commit).hasMessage("Item not found");
        assertThat(drive.list(alice.id(), team)).isEmpty();
        assertThat(drive.usage(bob.id())).isEqualTo(new QuotaLedger.Usage(1_000_000, 0, 0));
        assertThat(drive.check()).isEmpty();
    }

    @Test
    @DisplayName("An upload into a folder trashed meanwhile cannot commit until the folder is restored")
    void anUploadIntoATrashedFolderWaitsForItsRestore() {
        // Given
        String inbox = drive.createFolder(alice.id(), alice.rootFolderId(), "Inbox");
        byte[] scan = bytes("scan");
        UploadPlan plan = drive.startUpload(alice.id(), inbox, "scan.pdf", List.of(ref(scan)));
        drive.uploadChunk(alice.id(), plan.sessionId(), scan);
        drive.moveToTrash(alice.id(), inbox);

        // When
        Throwable whileTrashed = catchThrowable(() -> drive.commit(alice.id(), plan.sessionId()));
        drive.restore(alice.id(), inbox);
        UploadResult afterRestore = drive.commit(alice.id(), plan.sessionId());

        // Then
        assertThat(whileTrashed).hasMessage("This item is in the trash; restore it first");
        assertThat(afterRestore.outcome()).isEqualTo(Outcome.CREATED);
        assertThat(drive.path(alice.id(), afterRestore.fileId())).isEqualTo("/My Drive/Inbox/scan.pdf");
        assertThat(drive.check()).isEmpty();
    }

    @Test
    @DisplayName("Many people uploading, editing, moving, sharing, trashing and copying at once leave the drive consistent")
    void randomConcurrentUseKeepsTheDriveConsistent() {
        // Given
        List<User> people = List.of(alice, bob, carol);
        String shared = drive.createFolder(alice.id(), alice.rootFolderId(), "Shared");
        drive.share(alice.id(), shared, bob.id(), Role.EDITOR);
        drive.share(alice.id(), shared, carol.id(), Role.EDITOR);
        List<String> folders = new CopyOnWriteArrayList<>(List.of(shared, alice.rootFolderId(), bob.rootFolderId(),
                carol.rootFolderId()));
        List<String> files = new CopyOnWriteArrayList<>(List.of("none"));
        List<Throwable> unexpected = new CopyOnWriteArrayList<>();
        AtomicInteger succeeded = new AtomicInteger();

        // When
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int worker = 0; worker < 12; worker++) {
                Random random = new Random(worker);
                pool.submit(() -> {
                    for (int step = 0; step < 60; step++) {
                        try {
                            randomStep(random, people, folders, files);
                            succeeded.incrementAndGet();
                        } catch (StorageException refused) {
                            // refusals are part of normal use
                        } catch (Throwable e) {
                            unexpected.add(e);
                        }
                    }
                });
            }
        }

        // Then
        assertThat(succeeded.get()).as("enough steps succeed for the run to mean something").isGreaterThan(60);
        assertThat(unexpected).isEmpty();
        assertThat(drive.check()).isEmpty();
        for (User person : people) {
            for (StorageItem item : drive.storageOf(person.id())) {
                if (!item.inTrash()) {
                    long size = drive.versions(person.id(), item.fileId()).getLast().size();
                    assertThat(drive.download(person.id(), item.fileId())).hasSize((int) size);
                }
            }
            drive.emptyTrash(person.id());
        }
        clock.advance(Duration.ofDays(2));
        drive.expireUploads();
        drive.collectGarbage();
        assertThat(drive.check()).isEmpty();
    }

    // ------------------------------------------------------------------ helpers

    private void startDrive(DriveSettings settings) {
        drive = new DriveService(settings, clock, new SplittableRandom(7));
        alice = drive.createUser("Alice", 1_000_000);
        bob = drive.createUser("Bob", 1_000_000);
        carol = drive.createUser("Carol", 1_000_000);
    }

    private DriveClient client(User user) {
        return new DriveClient(drive, CHUNKER, user.id());
    }

    private UploadResult upload(User user, String folderId, String name, String content) {
        return client(user).upload(folderId, name, bytes(content));
    }

    private UploadResult update(User user, String fileId, int baseVersion, String content) {
        return client(user).update(fileId, baseVersion, bytes(content));
    }

    private String text(User user, String fileId) {
        return new String(drive.download(user.id(), fileId), UTF_8);
    }

    private static void attempt(Runnable move, AtomicInteger moved, List<String> refusals) {
        try {
            move.run();
            moved.incrementAndGet();
        } catch (StorageException e) {
            refusals.add(e.getMessage());
        }
    }

    private void randomStep(Random random, List<User> people, List<String> folders, List<String> files) {
        User who = pick(random, people);
        User other = pick(random, people);
        String folder = pick(random, folders);
        String file = pick(random, files);
        String item = random.nextBoolean() ? file : folder;
        switch (random.nextInt(13)) {
            case 0, 1 -> files.add(upload(who, folder, "f" + random.nextInt(8) + ".txt", randomText(random)).fileId());
            case 2 -> update(who, file, drive.versions(who.id(), file).getLast().number(), randomText(random));
            case 3 -> drive.move(who.id(), item, pick(random, folders));
            case 4 -> drive.share(who.id(), item, other.id(), random.nextBoolean() ? Role.VIEWER : Role.EDITOR);
            case 5 -> drive.unshare(who.id(), item, other.id());
            case 6 -> drive.moveToTrash(who.id(), item);
            case 7 -> drive.restore(who.id(), item);
            case 8 -> files.add(drive.copy(who.id(), file, folder));
            case 9 -> folders.add(drive.createFolder(who.id(), folder, "d" + random.nextInt(8)));
            case 10 -> drive.joinWithLink(other.id(), drive.createLink(who.id(), item, Role.VIEWER).token());
            case 11 -> drive.offerOwnership(who.id(), item, other.id());
            default -> drive.acceptOwnership(who.id(), item);
        }
        if (random.nextInt(40) == 0) {
            drive.emptyTrash(who.id());
        }
    }

    private static <T> T pick(Random random, List<T> items) {
        return items.get(random.nextInt(items.size()));
    }

    private static String randomText(Random random) {
        StringBuilder text = new StringBuilder();
        int length = 1 + random.nextInt(24);
        for (int i = 0; i < length; i++) {
            text.append((char) ('a' + random.nextInt(3)));
        }
        return text.toString();
    }

    private static ChunkRef ref(byte[] content) {
        return new ChunkRef(ChunkHash.of(content), content.length);
    }

    private static byte[] bytes(String text) {
        return text.getBytes(UTF_8);
    }
}
