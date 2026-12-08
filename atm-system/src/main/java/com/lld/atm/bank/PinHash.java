package com.lld.atm.bank;

/** Salt and derived key of a PIN. The PIN itself is never stored. */
public final class PinHash {

    private final byte[] salt;
    private final byte[] hash;

    PinHash(byte[] salt, byte[] hash) {
        this.salt = salt.clone();
        this.hash = hash.clone();
    }

    byte[] salt() {
        return salt.clone();
    }

    byte[] hash() {
        return hash.clone();
    }

    @Override
    public String toString() {
        return "PinHash[redacted]";
    }
}
