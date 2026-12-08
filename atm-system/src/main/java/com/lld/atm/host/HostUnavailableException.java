package com.lld.atm.host;

import com.lld.atm.AtmException;

/** No answer in time. The request may or may not have been applied by the bank. */
public class HostUnavailableException extends AtmException {

    public HostUnavailableException() {
        super("The bank did not answer in time");
    }
}
