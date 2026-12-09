package com.lld.otp.code;

/**
 * What a code is for. A code is bound to its purpose: one sent to sign in cannot confirm a password reset.
 * Purposes that act on an account answer requests for unknown addresses with a decoy (see {@link CodeService}).
 */
public enum Purpose {
    LOGIN(true),
    PASSWORD_RESET(true),
    CONTACT(false),
    TRANSACTION(true);

    private final boolean needsAccount;

    Purpose(boolean needsAccount) {
        this.needsAccount = needsAccount;
    }

    public boolean needsAccount() {
        return needsAccount;
    }
}
