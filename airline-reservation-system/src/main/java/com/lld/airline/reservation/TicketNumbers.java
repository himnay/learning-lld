package com.lld.airline.reservation;

import java.util.concurrent.atomic.AtomicLong;

/**
 * E-ticket numbers: a 3-digit airline code, a 9-digit serial and a check digit (the serial modulo 7), as in
 * "999-0000000011".
 */
public final class TicketNumbers {

    private final String airlineCode;
    private final AtomicLong serial = new AtomicLong();

    public TicketNumbers(String airlineCode) {
        if (!airlineCode.matches("\\d{3}")) {
            throw new IllegalArgumentException("An airline code is three digits");
        }
        this.airlineCode = airlineCode;
    }

    public String next() {
        long number = serial.incrementAndGet();
        return airlineCode + "-" + "%09d".formatted(number) + number % 7;
    }

    public static boolean valid(String ticket) {
        if (!ticket.matches("\\d{3}-\\d{10}")) {
            return false;
        }
        long number = Long.parseLong(ticket.substring(4, 13));
        return ticket.charAt(13) - '0' == number % 7;
    }
}
