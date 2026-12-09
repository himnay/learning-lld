package com.lld.otp.code;

import com.lld.otp.delivery.Channel;

/** Whether an address belongs to an account. Asked only for purposes that need one. */
@FunctionalInterface
public interface Directory {

    boolean knows(Channel channel, String address);
}
