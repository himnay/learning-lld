package com.lld.library.model;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A member's borrowing slots are an {@link AtomicInteger} claimed with CAS, so two desks lending
 * different books to the same member at the same time cannot exceed the tier limit.
 */
public final class Member {

    public enum Status { ACTIVE, SUSPENDED }

    private final String id;
    private final String name;
    private final MembershipTier tier;
    private final LocalDate membershipExpiresOn;
    private volatile Status status = Status.ACTIVE;
    private final AtomicInteger activeLoans = new AtomicInteger();
    private BigDecimal fineBalance = BigDecimal.ZERO; // guarded by this; negative means the library owes a credit

    public Member(String id, String name, MembershipTier tier, LocalDate membershipExpiresOn) {
        this.id = Objects.requireNonNull(id, "id");
        this.name = Objects.requireNonNull(name, "name");
        this.tier = Objects.requireNonNull(tier, "tier");
        this.membershipExpiresOn = Objects.requireNonNull(membershipExpiresOn, "membershipExpiresOn");
    }

    /** @return false if the member is already at the tier's limit. */
    public boolean tryAcquireLoanSlot() {
        while (true) {
            int current = activeLoans.get();
            if (current >= tier.maxLoans()) {
                return false;
            }
            if (activeLoans.compareAndSet(current, current + 1)) {
                return true;
            }
        }
    }

    public void releaseLoanSlot() {
        activeLoans.updateAndGet(n -> Math.max(0, n - 1));
    }

    public synchronized void addFine(BigDecimal amount) {
        fineBalance = fineBalance.add(amount);
    }

    /** Refund, e.g. a lost book turned up after it was paid for. May leave a credit. */
    public synchronized void credit(BigDecimal amount) {
        fineBalance = fineBalance.subtract(amount);
    }

    public synchronized void payFine(BigDecimal amount) {
        if (amount.signum() <= 0 || amount.compareTo(fineBalance) > 0) {
            throw new IllegalArgumentException("Payment must be between 0 and the balance " + fineBalance);
        }
        fineBalance = fineBalance.subtract(amount);
    }

    public synchronized BigDecimal fineBalance() {
        return fineBalance;
    }

    public void setStatus(Status status) {
        this.status = Objects.requireNonNull(status, "status");
    }

    public boolean isMembershipValidOn(LocalDate date) {
        return !date.isAfter(membershipExpiresOn);
    }

    public String id() {
        return id;
    }

    public String name() {
        return name;
    }

    public MembershipTier tier() {
        return tier;
    }

    public LocalDate membershipExpiresOn() {
        return membershipExpiresOn;
    }

    public Status status() {
        return status;
    }

    public int activeLoans() {
        return activeLoans.get();
    }
}
