package com.lld.atm.model;

import java.time.Instant;

/** One posting on an account; {@code amount} is negative for debits. */
public record LedgerEntry(Instant at, String description, Money amount, Money balanceAfter) { }
