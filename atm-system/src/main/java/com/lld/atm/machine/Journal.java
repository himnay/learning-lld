package com.lld.atm.machine;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The electronic journal: an append-only record of everything the machine did, used to settle disputes ("no
 * cash came out") and to reconcile with the bank. Card numbers appear masked; PINs never appear.
 */
public final class Journal {

    private final List<JournalEntry> entries = new CopyOnWriteArrayList<>();

    void record(Instant at, String text) {
        entries.add(new JournalEntry(at, text));
    }

    public List<JournalEntry> entries() {
        return List.copyOf(entries);
    }
}
