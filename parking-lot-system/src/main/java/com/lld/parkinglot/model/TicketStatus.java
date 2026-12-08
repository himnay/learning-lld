package com.lld.parkinglot.model;

/** Ticket lifecycle: ACTIVE -> PROCESSING -> PAID, with PROCESSING -> ACTIVE if payment fails. */
public enum TicketStatus {
    ACTIVE,
    /** An exit gate is charging this ticket. Acts as a lock so two gates cannot settle it twice. */
    PROCESSING,
    PAID
}
