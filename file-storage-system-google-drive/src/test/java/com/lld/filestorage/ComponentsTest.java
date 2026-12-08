package com.lld.filestorage;

import com.lld.filestorage.access.Role;
import com.lld.filestorage.chunk.ChunkHash;
import com.lld.filestorage.chunk.ChunkStore;
import com.lld.filestorage.chunk.Chunker;
import com.lld.filestorage.chunk.ContentDefinedChunker;
import com.lld.filestorage.chunk.FixedSizeChunker;
import com.lld.filestorage.node.FileNode;
import com.lld.filestorage.node.FileVersion;
import com.lld.filestorage.quota.QuotaLedger;
import com.lld.filestorage.support.MutableClock;
import com.lld.filestorage.sync.ChangeLog;
import com.lld.filestorage.sync.ChangePage;
import com.lld.filestorage.sync.ChangeView;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static com.lld.filestorage.sync.ChangeKind.ADDED;
import static com.lld.filestorage.sync.ChangeKind.RENAMED;
import static com.lld.filestorage.sync.ChangeKind.SHARED;
import static com.lld.filestorage.sync.ChangeKind.UNSHARED;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ComponentsTest {

    private static final Instant NOW = Instant.parse("2026-11-27T10:00:00Z");

    @Test
    @DisplayName("A chunk's address is the SHA-256 of its bytes, in hex")
    void aChunksAddressIsTheSha256OfItsBytes() {
        // When
        ChunkHash hash = ChunkHash.of(bytes("abc"));

        // Then
        assertThat(hash.hex()).isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        assertThat(hash).hasToString("ba7816bf");
        assertThat(ChunkHash.of(bytes("abc"))).isEqualTo(hash);
        assertThatThrownBy(() -> new ChunkHash("not-a-digest")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("Fixed-size chunking cuts every N bytes; the last chunk may be shorter, and empty content has no chunks")
    void fixedSizeChunkingCutsEveryNBytes() {
        // Given
        Chunker chunker = new FixedSizeChunker(4);

        // When
        List<byte[]> chunks = chunker.split(bytes("abcdefghij"));

        // Then
        assertThat(chunks).extracting(ComponentsTest::string).containsExactly("abcd", "efgh", "ij");
        assertThat(chunker.split(new byte[0])).isEmpty();
    }

    @Test
    @DisplayName("Content-defined chunks stay between the minimum and maximum size, average near min + average, and join back")
    void contentDefinedChunksStayWithinTheirBounds() {
        // Given
        Chunker chunker = new ContentDefinedChunker(4, 16, 64);
        byte[] content = text(1, 5_000);

        // When
        List<byte[]> chunks = chunker.split(content);

        // Then
        assertThat(join(chunks)).isEqualTo(content);
        assertThat(chunks.subList(0, chunks.size() - 1)).allSatisfy(chunk -> assertThat(chunk.length).isBetween(4, 64));
        assertThat((double) content.length / chunks.size()).isBetween(12.0, 32.0);
        assertThatThrownBy(() -> new ContentDefinedChunker(4, 24, 64)).hasMessage("The average size must be a power of two");
        assertThatThrownBy(() -> new ContentDefinedChunker(16, 16, 64)).hasMessage("Sizes must satisfy 0 < min < average < max");
    }

    @Test
    @DisplayName("Inserting one byte at the start shifts every fixed-size chunk but leaves almost every content-defined chunk as it was")
    void contentDefinedChunksSurviveAnInsertion() {
        // Given
        byte[] original = text(2, 4_000);
        byte[] edited = new byte[original.length + 1];
        edited[0] = 'X';
        System.arraycopy(original, 0, edited, 1, original.length);

        // When
        double fixedShared = sharedFraction(new FixedSizeChunker(16), original, edited);
        double contentDefinedShared = sharedFraction(new ContentDefinedChunker(4, 16, 64), original, edited);

        // Then
        assertThat(fixedShared).isLessThan(0.05);
        assertThat(contentDefinedShared).isGreaterThan(0.95);
    }

    @Test
    @DisplayName("The chunk store keeps one copy of each chunk however many uses it has, and serves bytes checked against their hash")
    void theChunkStoreKeepsOneCopyOfEachChunk() {
        // Given
        ChunkStore store = new ChunkStore(new MutableClock(NOW), Duration.ofHours(24));
        byte[] hello = bytes("hello");

        // When
        ChunkHash first = store.storeAndPin(hello);
        ChunkHash second = store.storeAndPin(hello.clone());
        store.addReference(first);
        store.addReference(first);
        hello[0] = 'j';

        // Then
        assertThat(second).isEqualTo(first);
        assertThat(store.stats()).isEqualTo(new ChunkStore.Stats(1, 5));
        assertThat(store.references(first)).isEqualTo(2);
        assertThat(store.pins(first)).isEqualTo(2);
        assertThat(string(store.read(first))).as("a later change to the caller's array is not stored").isEqualTo("hello");
        assertThat(store.sizeOf(first)).isEqualTo(5);
        assertThat(store.pin(ChunkHash.of(bytes("other")))).isFalse();
        assertThatThrownBy(() -> store.read(ChunkHash.of(bytes("other")))).hasMessageEndingWith("is missing");
    }

    @Test
    @DisplayName("Garbage collection deletes a chunk only when nothing references or pins it and the grace period has passed")
    void garbageCollectionWaitsForTheGracePeriod() {
        // Given
        MutableClock clock = new MutableClock(NOW);
        ChunkStore store = new ChunkStore(clock, Duration.ofHours(24));
        ChunkHash used = store.storeAndPin(bytes("used"));
        ChunkHash pinned = store.storeAndPin(bytes("pinned"));
        ChunkHash dropped = store.storeAndPin(bytes("dropped"));
        ChunkHash reused = store.storeAndPin(bytes("reused"));
        store.addReference(used);
        store.unpin(used);
        store.addReference(dropped);
        store.unpin(dropped);
        store.removeReference(dropped);
        store.unpin(reused);

        // When
        clock.advance(Duration.ofHours(23));
        int early = store.collectGarbage();
        store.pin(reused);
        store.unpin(reused);
        clock.advance(Duration.ofHours(1));
        int onTime = store.collectGarbage();

        // Then
        assertThat(early).isZero();
        assertThat(onTime).as("only the chunk unused for a full day").isEqualTo(1);
        assertThat(store.contains(dropped)).isFalse();
        assertThat(List.of(store.contains(used), store.contains(pinned), store.contains(reused))).containsOnly(true);
        assertThat(store.stats().bytes()).isEqualTo("used".length() + "pinned".length() + "reused".length());
        assertThatThrownBy(() -> store.unpin(used)).hasMessageEndingWith("is not pinned");
        assertThatThrownBy(() -> store.removeReference(pinned)).hasMessageEndingWith("has no references");
    }

    @Test
    @DisplayName("Fifty uploads reserving storage at the same moment never add up to more than the limit")
    void reservationsNeverGoOverTheLimit() {
        // Given
        QuotaLedger quota = new QuotaLedger();
        quota.open("U1", 1_000);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> attempts;

        // When
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            attempts = IntStream.range(0, 50).mapToObj(i -> pool.submit(() -> {
                start.await();
                return quota.reserve("U1", 300);
            })).toList();
            start.countDown();
        }

        // Then
        assertThat(attempts).filteredOn(Future::resultNow).hasSize(3);
        assertThat(quota.usage("U1")).isEqualTo(new QuotaLedger.Usage(1_000, 0, 900));
    }

    @Test
    @DisplayName("A reservation becomes use when an upload commits or goes back when it is abandoned; charges and credits apply at once")
    void reservationsBecomeUseOrGoBack() {
        // Given
        QuotaLedger quota = new QuotaLedger();
        quota.open("U1", 1_000);
        quota.reserve("U1", 400);
        quota.reserve("U1", 300);

        // When
        quota.settle("U1", 400, 400);
        quota.release("U1", 300);
        boolean charged = quota.charge("U1", 500);
        boolean tooMuch = quota.charge("U1", 200);
        quota.credit("U1", 100);

        // Then
        assertThat(charged).isTrue();
        assertThat(tooMuch).isFalse();
        assertThat(quota.usage("U1")).isEqualTo(new QuotaLedger.Usage(1_000, 800, 0));
        assertThat(quota.usage("U1").free()).isEqualTo(200);
        assertThatThrownBy(() -> quota.release("U1", 1)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> quota.credit("U1", 801)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> quota.open("U1", 5)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("Roles go viewer, editor, owner; each includes the ones before it and the stronger of two wins")
    void rolesAreOrdered() {
        // When / Then
        assertThat(Role.OWNER.atLeast(Role.EDITOR)).isTrue();
        assertThat(Role.EDITOR.atLeast(Role.EDITOR)).isTrue();
        assertThat(Role.VIEWER.atLeast(Role.EDITOR)).isFalse();
        assertThat(Role.max(Role.VIEWER, Role.EDITOR)).isEqualTo(Role.EDITOR);
        assertThat(Role.max(null, Role.VIEWER)).isEqualTo(Role.VIEWER);
        assertThat(Role.max(Role.OWNER, null)).isEqualTo(Role.OWNER);
    }

    @Test
    @DisplayName("The journal shows each person the changes that concern them, in order and a page at a time, including losing access")
    void theJournalFiltersByAudienceAndPages() {
        // Given
        ChangeLog log = new ChangeLog();
        log.append("N1", ADDED, NOW, Set.of(), Set.of("U1"));
        log.append("N2", ADDED, NOW, Set.of(), Set.of("U2"));
        log.append("N1", SHARED, NOW, Set.of("U1"), Set.of("U1", "U2"));
        log.append("N1", UNSHARED, NOW, Set.of("U1", "U2"), Set.of("U1"));
        log.append("N1", RENAMED, NOW, Set.of("U1"), Set.of("U1"));

        // When
        ChangePage first = log.since("U2", 0, 2);
        ChangePage second = log.since("U2", first.cursor(), 2);
        ChangePage owner = log.since("U1", 0, 10);

        // Then
        assertThat(first.changes()).containsExactly(new ChangeView(2, "N2", ADDED, true), new ChangeView(3, "N1", SHARED, true));
        assertThat(first.hasMore()).isTrue();
        assertThat(second.changes()).containsExactly(new ChangeView(4, "N1", UNSHARED, false));
        assertThat(second.hasMore()).isFalse();
        assertThat(second.cursor()).isEqualTo(5);
        assertThat(owner.changes()).extracting(ChangeView::sequence).containsExactly(1L, 3L, 4L, 5L);
        assertThat(log.latest()).isEqualTo(5);
    }

    @Test
    @DisplayName("A file keeps its versions oldest first up to a limit, and pruning never drops the current version")
    void versionsArePrunedOldestFirst() {
        // Given
        FileNode file = new FileNode("N9", "a.txt", "N1", "U1", version(1, 10), NOW);
        file.addVersion(version(2, 20), NOW);
        file.addVersion(version(3, 30), NOW);

        // When
        List<FileVersion> removed = file.pruneTo(2);

        // Then
        assertThat(removed).extracting(FileVersion::number).containsExactly(1);
        assertThat(file.versions()).extracting(FileVersion::number).containsExactly(2, 3);
        assertThat(file.current().number()).isEqualTo(3);
        assertThat(file.nextVersionNumber()).isEqualTo(4);
        assertThat(file.storedBytes()).isEqualTo(50);
        assertThat(file.pruneTo(0)).extracting(FileVersion::number).containsExactly(2);
        assertThat(file.versions()).extracting(FileVersion::number).containsExactly(3);
    }

    private static FileVersion version(int number, long size) {
        return new FileVersion(number, List.of(), size, "U1", NOW);
    }

    private static double sharedFraction(Chunker chunker, byte[] before, byte[] after) {
        Set<ChunkHash> old = chunker.split(before).stream().map(ChunkHash::of).collect(Collectors.toSet());
        List<byte[]> chunks = chunker.split(after);
        return (double) chunks.stream().filter(chunk -> old.contains(ChunkHash.of(chunk))).count() / chunks.size();
    }

    static byte[] text(long seed, int length) {
        Random random = new Random(seed);
        byte[] text = new byte[length];
        for (int i = 0; i < length; i++) {
            text[i] = (byte) (random.nextInt(6) == 0 ? ' ' : 'a' + random.nextInt(26));
        }
        return text;
    }

    private static byte[] join(List<byte[]> chunks) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        chunks.forEach(out::writeBytes);
        return out.toByteArray();
    }

    private static byte[] bytes(String text) {
        return text.getBytes(UTF_8);
    }

    private static String string(byte[] bytes) {
        return new String(bytes, UTF_8);
    }
}
