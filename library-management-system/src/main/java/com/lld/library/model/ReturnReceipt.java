package com.lld.library.model;

import java.math.BigDecimal;
import java.util.Optional;

/** Result of a return: the closed loan, the fine charged, and who the copy is now held for. */
public record ReturnReceipt(Loan loan, BigDecimal fine, Optional<Reservation> heldFor) {
}
