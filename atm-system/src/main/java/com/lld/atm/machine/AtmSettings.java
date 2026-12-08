package com.lld.atm.machine;

import com.lld.atm.model.Money;

import java.time.Duration;

/**
 * @param sessionTimeout   no key pressed for this long ends the session
 * @param cardTakeTimeout  a returned card not taken within this time is retained
 * @param cashTakeTimeout  cash not taken within this time is retracted and the withdrawal reversed
 * @param maxWithdrawal    most cash in one withdrawal (the bank's daily limit applies on top)
 * @param otherBankFee     what this ATM charges cards of other banks, shown before the customer confirms
 * @param statementLines   entries on a mini statement
 */
public record AtmSettings(Duration sessionTimeout, Duration cardTakeTimeout, Duration cashTakeTimeout,
                          Money maxWithdrawal, Money otherBankFee, int statementLines) {

    public static AtmSettings defaults() {
        return new AtmSettings(Duration.ofSeconds(60), Duration.ofSeconds(30), Duration.ofSeconds(30),
                Money.ofUnits(500), Money.of("2.50"), 5);
    }
}
