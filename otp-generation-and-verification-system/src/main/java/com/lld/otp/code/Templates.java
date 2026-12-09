package com.lld.otp.code;

import com.lld.otp.delivery.Channel;

import java.time.Duration;

/**
 * The words of each message. Texts end with an origin-bound line ("@app.example #123456", the WebOTP format): the
 * browser or phone fills the code in automatically, but only on that site, so a phishing page cannot have it filled.
 * A payment code names what it approves, so the person can see what they are confirming.
 */
final class Templates {

    private Templates() {
    }

    static String text(Channel channel, Purpose purpose, String code, String context, CodeSettings settings) {
        String app = settings.appName();
        String expiry = describe(settings.ttl());
        String body = switch (purpose) {
            case LOGIN -> code + " is your " + app + " code to sign in. It expires in " + expiry
                    + ". Never share it with anyone.";
            case PASSWORD_RESET -> code + " is your " + app + " code to reset your password. It expires in " + expiry
                    + ". Never share it with anyone.";
            case CONTACT -> code + " is your " + app + " code to confirm this "
                    + (channel == Channel.SMS ? "number" : "address") + ". It expires in " + expiry + ".";
            case TRANSACTION -> code + " is your " + app + " code to confirm paying " + context
                    + ". Only use it if you are making this payment.";
        };
        return channel == Channel.SMS
                ? body + "\n\n@" + settings.domain() + " #" + code
                : body + "\n\nIf you didn't ask for this code, you can ignore this email.";
    }

    private static String describe(Duration ttl) {
        long minutes = ttl.toMinutes();
        return minutes >= 1 ? minutes + (minutes == 1 ? " minute" : " minutes") : ttl.toSeconds() + " seconds";
    }
}
