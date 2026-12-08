package com.lld.library.notification;

import com.lld.library.model.Loan;
import com.lld.library.model.Reservation;

/** Observer for email/SMS. Called after locks are released; a failing listener is logged and skipped. */
public interface LibraryEventListener {

    default void onHoldReady(Reservation reservation) {
    }

    default void onHoldExpired(Reservation reservation) {
    }

    default void onDueSoon(Loan loan) {
    }

    default void onOverdue(Loan loan, long daysLate) {
    }
}
