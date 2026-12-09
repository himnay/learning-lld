package com.lld.airline.reservation;

public record PaymentResult(boolean approved, String reference) {

    public static PaymentResult approved(String reference) {
        return new PaymentResult(true, reference);
    }

    public static PaymentResult declined() {
        return new PaymentResult(false, null);
    }
}
