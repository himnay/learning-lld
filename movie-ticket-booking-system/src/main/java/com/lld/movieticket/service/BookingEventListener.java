package com.lld.movieticket.service;

import com.lld.movieticket.model.Booking;

import java.math.BigDecimal;

/** Observer for e-tickets, emails, analytics. Default methods so listeners pick what they need. */
public interface BookingEventListener {

    default void onBookingConfirmed(Booking booking) {
    }

    default void onBookingCancelled(Booking booking, BigDecimal refund) {
    }

    default void onBookingExpired(Booking booking) {
    }
}
