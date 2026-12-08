package com.lld.atm.machine;

/** The result of handling an event in a state: where the ATM goes next and what it shows. */
public record Transition(AtmState next, Screen screen) { }
