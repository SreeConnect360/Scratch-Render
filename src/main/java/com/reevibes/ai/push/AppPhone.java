package com.reevibes.ai.push;

/** A phone with the app, the version of the app on it and the language its owner chose. */
record AppPhone(String token, int build, String language) {

    private static final int DRAWS_SINCE = 26;

    /** Newer apps draw messages in the shop's own design. For older ones Android shows them as plain text. */
    boolean drawsItself() {
        return build >= DRAWS_SINCE;
    }
}
