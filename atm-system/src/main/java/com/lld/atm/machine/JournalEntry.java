package com.lld.atm.machine;

import java.time.Instant;

public record JournalEntry(Instant at, String text) { }
