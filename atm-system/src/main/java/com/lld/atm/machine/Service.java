package com.lld.atm.machine;

/** Menu entries. Withdrawal and deposit disappear when their hardware cannot serve. */
public enum Service {
    WITHDRAW("Withdraw cash"),
    DEPOSIT("Deposit cash"),
    BALANCE("Balance"),
    TRANSFER("Transfer between your accounts"),
    STATEMENT("Mini statement"),
    CHANGE_PIN("Change PIN");

    private final String label;

    Service(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
