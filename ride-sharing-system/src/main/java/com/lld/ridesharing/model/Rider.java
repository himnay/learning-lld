package com.lld.ridesharing.model;

/**
 * A rider: the card token to pay with (never the card number), the rating drivers gave them, and any amount a
 * declined card left unpaid. The rider's monitor guards the balance.
 */
public final class Rider {

    private final String id;
    private final String name;
    private final Rating rating = new Rating();
    private volatile String cardToken;
    private Money unpaid = Money.ZERO;
    private int settlements;

    public Rider(String id, String name, String cardToken) {
        this.id = id;
        this.name = name;
        this.cardToken = cardToken;
    }

    public String id() {
        return id;
    }

    public String name() {
        return name;
    }

    public String cardToken() {
        return cardToken;
    }

    public void updateCard(String cardToken) {
        this.cardToken = cardToken;
    }

    public Rating rating() {
        return rating;
    }

    public synchronized Money unpaid() {
        return unpaid;
    }

    public synchronized void owe(Money amount) {
        unpaid = unpaid.plus(amount);
    }

    /** Key for the next payment of the balance: a retry after a timeout reuses it, a later balance gets a new one. */
    public synchronized String nextSettlementKey() {
        return id + "/balance-" + (settlements + 1);
    }

    public synchronized void settled(Money amount) {
        unpaid = unpaid.minus(amount);
        settlements++;
    }

    @Override
    public String toString() {
        return name;
    }
}
