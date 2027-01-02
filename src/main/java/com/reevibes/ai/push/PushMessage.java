package com.reevibes.ai.push;

import java.util.function.UnaryOperator;

/** A row of shop_notifications that still has to reach browsers. No user means everyone. */
record PushMessage(String id, String kind, String title, String body, String link, String image,
                   String itemId, String userId) {

    PushMessage translated(UnaryOperator<String> say) {
        return new PushMessage(id, kind, say.apply(title), say.apply(body), link, image, itemId, userId);
    }
}
