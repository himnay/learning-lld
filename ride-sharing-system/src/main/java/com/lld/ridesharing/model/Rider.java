package com.lld.ridesharing.model;

/**
 * A rider: the card token to pay with (never the card number), the rating drivers gave them, and any amount a
 * declined card left unpaid. The rider's monitor guards the balance.
 */
public final class Rider {

    /** One payment of the balance, always sent with the same key, card and amount. */
    public record Settlement(String key, String card, Money amount) {
    }

    private final String id;
    private final String name;
    private final Rating rating = new Rating();
    private volatile String cardToken;
    private Money unpaid = Money.ZERO;
    private int settlements;
    private Settlement settlement;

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

    /**
     * The payment of the balance. Until the provider answers, it stays the same, even if the rider has a new card or
     * owes more by now. What was added meanwhile is left for the next payment.
     */
    public synchronized Settlement settlement() {
        if (settlement == null) {
            settlement = new Settlement(id + "/balance-" + (settlements + 1), cardToken, unpaid);
        }
        return settlement;
    }

    public synchronized void settlementDeclined() {
        settlement = null;
    }

    public synchronized void settled() {
        unpaid = unpaid.minus(settlement.amount());
        settlement = null;
        settlements++;
    }

    @Override
    public String toString() {
        return name;
    }
}
