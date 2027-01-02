package com.reevibes.ai.push;

import com.reevibes.ai.security.ApiException;
import com.reevibes.ai.words.Language;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;

/** Which phones with the app belong to which customer. */
@Repository
public class AppDevices {

    private static final int DEVICES_PER_CUSTOMER = 10;

    private final JdbcTemplate jdbc;

    public AppDevices(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void save(String customerId, String token, int build, String language) {
        if (token == null || !token.matches("[A-Za-z0-9_:.\\-]{20,500}")) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "This phone's notification address could not be used.");
        }
        jdbc.update("""
                INSERT INTO private.app_devices (token, user_id, build, language) VALUES (?, ?, ?, ?)
                ON CONFLICT (token) DO UPDATE SET user_id = excluded.user_id, build = excluded.build,
                  language = excluded.language, created_at = now()
                """, token, customerId, build, Language.codeOf(language));
        jdbc.update("""
                DELETE FROM private.app_devices WHERE token IN (
                  SELECT token FROM private.app_devices WHERE user_id = ? ORDER BY created_at DESC OFFSET ?)
                """, customerId, DEVICES_PER_CUSTOMER);
    }

    public void forget(String customerId, String token) {
        jdbc.update("DELETE FROM private.app_devices WHERE token = ? AND user_id = ?", token, customerId);
    }

    void forget(AppPhone phone) {
        jdbc.update("DELETE FROM private.app_devices WHERE token = ?", phone.token());
    }

    public int countCustomers() {
        return jdbc.queryForObject("SELECT count(DISTINCT user_id) FROM private.app_devices", Integer.class);
    }

    /** The same people the browsers get it for. */
    List<AppPhone> receiversOf(PushMessage message) {
        return jdbc.query("""
                SELECT d.token, d.build, d.language FROM private.app_devices d JOIN public.customer_accounts c ON c.id = d.user_id
                WHERE lower(coalesce(c.status, '')) <> 'suspended'
                  AND (?::text IS NULL OR d.user_id = ?)
                  AND NOT (? = 'sale' AND EXISTS (
                    SELECT 1 FROM public.shop_notifications own
                    WHERE own.kind = 'price_drop' AND own.item_id = ? AND own.user_id = d.user_id))
                """, (row, index) -> new AppPhone(row.getString(1), row.getInt(2), row.getString(3)),
                message.userId(), message.userId(), message.kind(), message.itemId());
    }
}
