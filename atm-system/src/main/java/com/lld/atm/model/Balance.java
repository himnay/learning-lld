package com.lld.atm.model;

/** Ledger balance and what can be spent now (ledger minus holds for withdrawals not yet completed). */
public record Balance(Money ledger, Money available) { }
