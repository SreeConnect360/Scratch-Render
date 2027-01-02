package com.reevibes.ai.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.reevibes.ai.model.ReturnRequest;
import com.reevibes.ai.model.ShopOrder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Tells one customer something: in their bell, and through it in their browser and phone. */
@Service
public class CustomerNotifier {

    public static final String ORDER = "order";
    public static final String REVIEW = "review";
    private static final String INFO = "info";
    private static final int MAX_TITLE = 120;
    private static final int MAX_BODY = 500;
    private static final Logger log = LoggerFactory.getLogger(CustomerNotifier.class);

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public CustomerNotifier(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** Opens that order, where its parcel and its refund can be followed, and shows the first piece in it. */
    public void order(ShopOrder order, String title, String body) {
        send(order.getUserId(), ORDER, order.getId(), title, body, photoOf(order));
    }

    /** Opens the order the piece belongs to, and shows that piece. */
    public void returned(ReturnRequest request, String title, String body) {
        send(request.getCustomerId(), ORDER, request.getOrderId(), title, body, photoOf(request.getProductId()));
    }

    private String photoOf(ShopOrder order) {
        try {
            JsonNode items = json.readTree(order.getItemsJson() == null ? "[]" : order.getItemsJson());
            for (JsonNode item : items) {
                String photo = photoOf(item.path("productId").asText(null));
                if (photo != null) {
                    return photo;
                }
                if (item.path("image").asText("").startsWith("https://")) {
                    return item.path("image").asText();
                }
            }
        } catch (JsonProcessingException e) {
            // A message without its photo is better than none.
            log.warn("The pieces of order {} cannot be read: {}", order.getId(), e.getMessage());
        }
        return null;
    }

    /** Today's photo from the catalogue. */
    private String photoOf(String productId) {
        return productId == null ? null : jdbc.queryForList(
                "SELECT image FROM public.admin_product_catalog WHERE id = ? AND image LIKE 'https://%'", String.class, productId)
                .stream().findFirst().orElse(null);
    }

    public void wallet(String customerId, String title, String body) {
        write(customerId, INFO, null, title, body, "/account?tab=coupons", null);
    }

    public void send(String customerId, String kind, String orderId, String title, String body, String image) {
        write(customerId, kind, orderId, title, body, "/orders?order=" + orderId, image);
    }

    private void write(String customerId, String kind, String itemId, String title, String body, String link, String image) {
        String picture = image == null || image.isBlank() || image.startsWith("data:") || image.length() > 1000 ? null : image;
        // Orders of deleted accounts have nobody left to tell.
        jdbc.update("""
                INSERT INTO public.shop_notifications (kind, title, body, link, image, item_id, user_id, source)
                SELECT ?, ?, ?, ?, ?, ?, id, 'auto' FROM public.customer_accounts WHERE id = ?
                """, kind, cut(title, MAX_TITLE), cut(body, MAX_BODY), link, picture, itemId, customerId);
    }

    private static String cut(String text, int length) {
        return text.length() <= length ? text : text.substring(0, length - 1) + "…";
    }
}
