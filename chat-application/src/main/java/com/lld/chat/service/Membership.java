package com.lld.chat.service;

import com.lld.chat.model.Role;

/** Mutable, guarded by the owning conversation's lock. */
final class Membership {

    final String userId;
    final long joinedSeq;
    /** First seq this member may read (1 when history is visible to new members). */
    final long visibleFromSeq;
    /** First seq pushed to this member's devices by sync (founders 1, later joiners their join event). */
    final long syncFromSeq;
    Role role;
    /** Seq of the MemberLeft event, 0 while active. */
    long leftSeq;

    Membership(String userId, Role role, long joinedSeq, long visibleFromSeq, long syncFromSeq) {
        this.userId = userId;
        this.role = role;
        this.joinedSeq = joinedSeq;
        this.visibleFromSeq = visibleFromSeq;
        this.syncFromSeq = syncFromSeq;
    }

    boolean active() {
        return leftSeq == 0;
    }

    long visibleUntil(long lastSeq) {
        return active() ? lastSeq : leftSeq;
    }

    boolean canSee(long seq, long lastSeq) {
        return seq >= visibleFromSeq && seq <= visibleUntil(lastSeq);
    }
}
