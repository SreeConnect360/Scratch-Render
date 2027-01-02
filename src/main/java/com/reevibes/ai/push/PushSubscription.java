package com.reevibes.ai.push;

/** One browser that allowed notifications, and the language its owner reads the shop in. */
public record PushSubscription(String endpoint, String p256dh, String auth, String language) {
}
