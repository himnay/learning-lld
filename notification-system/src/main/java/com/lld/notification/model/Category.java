package com.lld.notification.model;

public enum Category {
    /** OTPs, password resets, login alerts: cannot be turned off and ignore quiet hours. */
    SECURITY(true, true),
    TRANSACTIONAL(false, true),
    SOCIAL(false, true),
    /** Opt-in only (consent rules such as GDPR). */
    MARKETING(false, false);

    private final boolean mandatory;
    private final boolean enabledByDefault;

    Category(boolean mandatory, boolean enabledByDefault) {
        this.mandatory = mandatory;
        this.enabledByDefault = enabledByDefault;
    }

    public boolean mandatory() {
        return mandatory;
    }

    public boolean enabledByDefault() {
        return enabledByDefault;
    }
}
