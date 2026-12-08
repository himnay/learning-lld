package com.lld.movieticket.payment;

public record PaymentResult(boolean success, String reference, String failureReason) {

    public static PaymentResult success(String reference) {
        return new PaymentResult(true, reference, null);
    }

    public static PaymentResult failure(String reason) {
        return new PaymentResult(false, null, reason);
    }
}
