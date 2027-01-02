package com.reevibes.ai.push;

/** A phone with the app, and the version of the app on it. */
record AppPhone(String token, int build) {

    private static final int DRAWS_SINCE = 26;

    /** Newer apps draw messages in the shop's own design. For older ones Android shows them as plain text. */
    boolean drawsItself() {
        return build >= DRAWS_SINCE;
    }
}
