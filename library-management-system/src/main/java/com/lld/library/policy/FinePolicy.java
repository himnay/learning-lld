package com.lld.library.policy;

import java.math.BigDecimal;
import java.time.LocalDate;

@FunctionalInterface
public interface FinePolicy {

    BigDecimal fineFor(LocalDate dueOn, LocalDate returnedOn);
}
