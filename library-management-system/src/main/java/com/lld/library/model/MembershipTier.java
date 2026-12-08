package com.lld.library.model;

/** Borrowing policy per tier, kept as data so new tiers need no code change elsewhere. */
public enum MembershipTier {
    STANDARD(3, 14, 1),
    PREMIUM(10, 28, 3);

    private final int maxLoans;
    private final int loanDays;
    private final int maxRenewals;

    MembershipTier(int maxLoans, int loanDays, int maxRenewals) {
        this.maxLoans = maxLoans;
        this.loanDays = loanDays;
        this.maxRenewals = maxRenewals;
    }

    public int maxLoans() {
        return maxLoans;
    }

    public int loanDays() {
        return loanDays;
    }

    public int maxRenewals() {
        return maxRenewals;
    }
}
