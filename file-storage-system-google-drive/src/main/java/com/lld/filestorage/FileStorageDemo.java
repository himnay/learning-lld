package com.lld.filestorage;

import com.lld.filestorage.access.Role;
import com.lld.filestorage.access.ShareLink;
import com.lld.filestorage.chunk.ChunkHash;
import com.lld.filestorage.chunk.Chunker;
import com.lld.filestorage.chunk.ContentDefinedChunker;
import com.lld.filestorage.chunk.FixedSizeChunker;
import com.lld.filestorage.client.DriveClient;
import com.lld.filestorage.drive.DriveService;
import com.lld.filestorage.drive.DriveSettings;
import com.lld.filestorage.drive.Entry;
import com.lld.filestorage.drive.User;
import com.lld.filestorage.sync.ChangePage;
import com.lld.filestorage.sync.ChangeView;
import com.lld.filestorage.upload.ChunkRef;
import com.lld.filestorage.upload.UploadPlan;
import com.lld.filestorage.upload.UploadResult;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static java.nio.charset.StandardCharsets.UTF_8;

/** A walk through the drive: deduplicated uploads, edits, sharing, conflicts, sync, links, ownership, trash, quotas. */
public final class FileStorageDemo {

    private static final Chunker CHUNKER = new ContentDefinedChunker(2 * 1024, 8 * 1024, 32 * 1024);

    private final DemoClock clock = new DemoClock(Instant.parse("2026-11-27T09:00:00Z"));
    private final DriveService drive = new DriveService(DriveSettings.defaults(), clock, new SplittableRandom(42));
    private final User alice = drive.createUser("Alice", 2_000_000);
    private final User bob = drive.createUser("Bob", 2_000_000);
    private final User carol = drive.createUser("Carol", 2_000_000);
    private final User dana = drive.createUser("Dana", 100_000);
    private final Map<String, String> labels = new HashMap<>();

    public static void main(String[] args) {
        new FileStorageDemo().run();
    }

    private void run() {
        section(1, "Four people, each with a My Drive and a storage limit");
        for (User user : List.of(alice, bob, carol, dana)) {
            System.out.printf("  %-5s %s, limit %s%n", user.name(), user.id(), size(drive.usage(user.id()).limit()));
        }

        section(2, "Uploading: only the chunks the drive lacks travel");
        byte[] video = randomBytes(1, 300_000);
        DriveClient alicesLaptop = new DriveClient(drive, CHUNKER, alice.id());
        UploadResult holiday = alicesLaptop.upload(alice.rootFolderId(), "holiday.mov", video);
        System.out.printf("  Alice's laptop uploads holiday.mov, %s in %d chunks: sent %s%n", size(video.length),
                CHUNKER.split(video).size(), size(alicesLaptop.bytesSent()));
        String backup = drive.createFolder(alice.id(), alice.rootFolderId(), "Backup");
        DriveClient alicesPhone = new DriveClient(drive, CHUNKER, alice.id());
        alicesPhone.upload(backup, "holiday.mov", video);
        System.out.printf("  Alice's phone saves the same video in Backup: sent %s%n", size(alicesPhone.bytesSent()));
        DriveClient bobsLaptop = new DriveClient(drive, CHUNKER, bob.id());
        bobsLaptop.upload(bob.rootFolderId(), "holiday.mov", video);
        System.out.printf("  Bob uploads the same video: sent %s, because nobody may learn what others store%n",
                size(bobsLaptop.bytesSent()));
        System.out.printf("  Stored once: %s. Charged: Alice %s, Bob %s%n", size(drive.storageStats().bytes()),
                size(used(alice)), size(used(bob)));

        section(3, "Editing: content-defined chunks survive an insertion");
        byte[] thesis = text(2, 120_000);
        UploadResult thesisFile = alicesLaptop.upload(alice.rootFolderId(), "thesis.txt", thesis);
        byte[] edited = insert(thesis, 500, "A new opening sentence moves every later byte along. ");
        System.out.printf("  After an insertion near the start, fixed 8 KiB chunks keep %s; content-defined chunks keep %s%n",
                unchanged(new FixedSizeChunker(8 * 1024), thesis, edited), unchanged(CHUNKER, thesis, edited));
        long sentBefore = alicesLaptop.bytesSent();
        UploadResult thesisV2 = alicesLaptop.update(thesisFile.fileId(), 1, edited);
        System.out.printf("  Saving version %d of thesis.txt sends %s of %s%n", thesisV2.version(),
                size(alicesLaptop.bytesSent() - sentBefore), size(edited.length));

        section(4, "Sharing: access flows down the folder tree");
        long carolsCursor = drive.latestCursor();
        String team = label(drive.createFolder(alice.id(), alice.rootFolderId(), "Team"), "Team");
        String drafts = label(drive.createFolder(alice.id(), team, "Drafts"), "Drafts");
        UploadResult brief = upload(alice, team, "brief.txt", "Launch on Friday.");
        UploadResult plan = upload(alice, drafts, "plan.txt", "Step 1: write the plan.");
        drive.share(alice.id(), team, bob.id(), Role.VIEWER);
        drive.share(alice.id(), drafts, bob.id(), Role.EDITOR);
        drive.share(alice.id(), team, carol.id(), Role.VIEWER);
        System.out.println("  Who can open plan.txt: " + names(drive.whoHasAccess(alice.id(), plan.fileId())));
        System.out.println("  Alice sees " + drive.path(alice.id(), plan.fileId()) + "; Bob sees "
                + drive.path(bob.id(), plan.fileId()));
        refused("Carol renames brief.txt", () -> drive.rename(carol.id(), brief.fileId(), "mine.txt"));
        refused("Dana opens brief.txt", () -> drive.download(dana.id(), brief.fileId()));
        refused("Dana opens an id that does not exist", () -> drive.download(dana.id(), "N999"));

        section(5, "Conflict: two devices edit plan.txt from version 1");
        UploadResult alicesSave = update(alice, plan.fileId(), 1, "Step 1: write the plan. Step 2: ship it.");
        UploadResult bobsSave = update(bob, plan.fileId(), 1, "Step 1: write the plan carefully.");
        label(bobsSave.fileId(), bobsSave.name());
        System.out.printf("  Alice saves first: %s, version %d%n", alicesSave.outcome(), alicesSave.version());
        System.out.printf("  Bob saves second: %s \"%s\"%n", bobsSave.outcome(), bobsSave.name());
        System.out.println("  Drafts holds: " + drive.list(bob.id(), drafts).stream().map(Entry::name).toList());

        section(6, "Sync: Carol's device catches up from its cursor");
        drive.move(alice.id(), brief.fileId(), alice.rootFolderId());
        ChangePage page = drive.changes(carol.id(), carolsCursor, 50);
        for (ChangeView change : page.changes()) {
            System.out.printf("  #%-3d %-9s %-45s %s%n", change.sequence(), change.kind(),
                    labels.getOrDefault(change.nodeId(), change.nodeId()),
                    change.visible() ? "show or refresh" : "remove from this device");
        }

        section(7, "Links: anyone with the link, until it is removed");
        String photos = label(drive.createFolder(alice.id(), alice.rootFolderId(), "Photos"), "Photos");
        UploadResult beach = upload(alice, photos, "beach.jpg", "(pretend this is a photo)");
        ShareLink link = drive.createLink(alice.id(), photos, Role.VIEWER);
        System.out.println("  Token " + link.token() + ": 128 random bits, so it cannot be guessed");
        System.out.println("  Someone not signed in downloads beach.jpg: "
                + new String(drive.downloadWithLink(link.token(), beach.fileId()), UTF_8));
        drive.joinWithLink(dana.id(), link.token());
        System.out.println("  Dana signs in with the link and is listed: "
                + names(drive.whoHasAccess(alice.id(), photos)));
        drive.removeLink(alice.id(), photos);
        refused("The link after Alice removes it", () -> drive.downloadWithLink(link.token(), beach.fileId()));
        System.out.println("  Dana keeps the grant she joined with: "
                + drive.roleOf(dana.id(), beach.fileId()).orElseThrow());

        section(8, "Ownership: offered, then accepted");
        drive.share(alice.id(), holiday.fileId(), dana.id(), Role.VIEWER);
        drive.offerOwnership(alice.id(), holiday.fileId(), dana.id());
        refused("Dana accepts holiday.mov", () -> drive.acceptOwnership(dana.id(), holiday.fileId()));
        drive.share(alice.id(), holiday.fileId(), bob.id(), Role.VIEWER);
        drive.offerOwnership(alice.id(), holiday.fileId(), bob.id());
        drive.acceptOwnership(bob.id(), holiday.fileId());
        System.out.println("  Bob accepts. Who can open it: " + names(drive.whoHasAccess(bob.id(), holiday.fileId())));
        System.out.printf("  Charged now: Alice %s, Bob %s%n", size(used(alice)), size(used(bob)));

        section(9, "Trash: nobody loses their files when someone else tidies up");
        UploadResult bobsNotes = upload(bob, drafts, "bob-notes.txt", "Bob's notes");
        drive.moveToTrash(alice.id(), team);
        System.out.println("  Alice trashes Team. Bob's notes go home to " + drive.path(bob.id(), bobsNotes.fileId()));
        refused("Bob opens plan.txt", () -> drive.download(bob.id(), plan.fileId()));
        clock.advance(Duration.ofDays(30));
        System.out.printf("  30 days later the trash empties itself: %d item deleted, Alice is charged %s%n",
                drive.purgeExpiredTrash(), size(used(alice)));
        System.out.printf("  Garbage collection right away deletes %d chunks; a download may still be reading them%n",
                drive.collectGarbage());
        clock.advance(Duration.ofDays(1));
        System.out.printf("  A day later it deletes %d unused chunks%n", drive.collectGarbage());

        section(10, "Quota: ten uploads at the same moment never overfill a drive");
        List<Future<UploadResult>> uploads;
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            uploads = IntStream.range(0, 10).mapToObj(i -> pool.submit(() -> new DriveClient(drive, CHUNKER, dana.id())
                    .upload(dana.rootFolderId(), "scan" + i + ".pdf", randomBytes(100 + i, 15_000)))).toList();
        }
        Map<Future.State, List<Future<UploadResult>>> outcomes = uploads.stream()
                .collect(Collectors.groupingBy(Future::state));
        System.out.printf("  Dana (limit %s): %d saved, %d refused with \"%s\"%n", size(drive.usage(dana.id()).limit()),
                outcomes.getOrDefault(Future.State.SUCCESS, List.of()).size(),
                outcomes.getOrDefault(Future.State.FAILED, List.of()).size(),
                outcomes.getOrDefault(Future.State.FAILED, List.of()).getFirst().exceptionNow().getMessage());

        section(11, "Interrupted and abandoned uploads, then a consistency check");
        List<byte[]> parts = CHUNKER.split(randomBytes(3, 100_000));
        Map<ChunkHash, byte[]> byHash = parts.stream()
                .collect(Collectors.toMap(ChunkHash::of, Function.identity(), (first, second) -> first));
        UploadPlan dataset = drive.startUpload(carol.id(), carol.rootFolderId(), "dataset.csv", refs(parts));
        drive.uploadChunk(carol.id(), dataset.sessionId(), parts.get(0));
        drive.uploadChunk(carol.id(), dataset.sessionId(), parts.get(1));
        UploadPlan resumed = drive.resume(carol.id(), dataset.sessionId());
        System.out.printf("  Carol's connection drops after 2 of %d chunks; on resume the drive asks for %d%n",
                parts.size(), resumed.missing().size());
        resumed.missing().forEach(hash -> drive.uploadChunk(carol.id(), dataset.sessionId(), byHash.get(hash)));
        UploadResult saved = drive.commit(carol.id(), dataset.sessionId());
        System.out.printf("  It sends those, commits, and %s is saved as version %d%n", saved.name(), saved.version());
        drive.startUpload(carol.id(), carol.rootFolderId(), "draft.mov", refs(CHUNKER.split(randomBytes(4, 50_000))));
        System.out.printf("  Another upload is abandoned with %s reserved%n", size(drive.usage(carol.id()).reserved()));
        clock.advance(Duration.ofHours(24));
        System.out.printf("  A day later %d upload expires, and Carol's reservation drops to %s%n", drive.expireUploads(),
                size(drive.usage(carol.id()).reserved()));
        List<String> problems = drive.check();
        System.out.println("  Consistency check: " + (problems.isEmpty() ? "no problems" : problems));
    }

    private UploadResult upload(User user, String folderId, String name, String content) {
        UploadResult result = new DriveClient(drive, CHUNKER, user.id()).upload(folderId, name, content.getBytes(UTF_8));
        label(result.fileId(), result.name());
        return result;
    }

    private UploadResult update(User user, String fileId, int baseVersion, String content) {
        return new DriveClient(drive, CHUNKER, user.id()).update(fileId, baseVersion, content.getBytes(UTF_8));
    }

    private String label(String id, String name) {
        labels.put(id, name);
        return id;
    }

    private long used(User user) {
        return drive.usage(user.id()).used();
    }

    private String names(Map<String, Role> access) {
        return access.entrySet().stream()
                .map(entry -> drive.user(entry.getKey()).name() + " " + entry.getValue())
                .collect(Collectors.joining(", "));
    }

    private static void section(int number, String title) {
        System.out.printf("%n%d. %s%n", number, title);
    }

    private static void refused(String what, Runnable action) {
        try {
            action.run();
            System.out.println("  " + what + ": allowed");
        } catch (StorageException e) {
            System.out.println("  " + what + ": refused, \"" + e.getMessage() + "\"");
        }
    }

    private static String unchanged(Chunker chunker, byte[] before, byte[] after) {
        Set<ChunkHash> old = chunker.split(before).stream().map(ChunkHash::of).collect(Collectors.toSet());
        List<byte[]> chunks = chunker.split(after);
        long same = chunks.stream().filter(chunk -> old.contains(ChunkHash.of(chunk))).count();
        return same + " of " + chunks.size();
    }

    private static List<ChunkRef> refs(List<byte[]> parts) {
        return parts.stream().map(part -> new ChunkRef(ChunkHash.of(part), part.length)).toList();
    }

    private static byte[] insert(byte[] content, int at, String text) {
        byte[] extra = text.getBytes(UTF_8);
        byte[] result = new byte[content.length + extra.length];
        System.arraycopy(content, 0, result, 0, at);
        System.arraycopy(extra, 0, result, at, extra.length);
        System.arraycopy(content, at, result, at + extra.length, content.length - at);
        return result;
    }

    private static byte[] randomBytes(long seed, int length) {
        byte[] bytes = new byte[length];
        new Random(seed).nextBytes(bytes);
        return bytes;
    }

    private static byte[] text(long seed, int length) {
        String[] words = {"the", "drive", "keeps", "every", "chunk", "once", "and", "a", "folder", "shares",
                "its", "files", "with", "people", "who", "sync", "new", "versions", "of", "them"};
        Random random = new Random(seed);
        StringBuilder text = new StringBuilder();
        while (text.length() < length) {
            text.append(words[random.nextInt(words.length)]).append(random.nextInt(14) == 0 ? ".\n" : " ");
        }
        return text.substring(0, length).getBytes(UTF_8);
    }

    private static String size(long bytes) {
        return "%,d bytes".formatted(bytes);
    }

    /** A clock the demo moves forward by hand, to show what happens days later. */
    private static final class DemoClock extends Clock {

        private volatile Instant now;

        private DemoClock(Instant start) {
            this.now = start;
        }

        private void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
