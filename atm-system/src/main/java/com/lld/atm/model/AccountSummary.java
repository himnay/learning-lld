package com.lld.atm.model;

/** An account the card may use, as shown on the ATM's account picker. */
public record AccountSummary(String id, AccountType type) { }
