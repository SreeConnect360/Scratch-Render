package com.reevibes.ai.push;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.reevibes.ai.words.Language;
import com.reevibes.ai.words.ShopTranslator;
import com.reevibes.ai.words.Words;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Sends new shop notifications to browsers and phones. The admin's own messages go out on the next round. Automatic
 * ones wait a few minutes, so ten products added in a row reach people as one message.
 */
@Service
public class PushSender {

    private static final Logger log = LoggerFactory.getLogger(PushSender.class);
    private static final int BATCH = 50;
    /** Browsers refuse messages over 4096 bytes including the encryption around them. */
    private static final int MAX_BYTES = 3900;

    private final JdbcTemplate jdbc;
    private final PushSubscriptionStore subscriptions;
    private final PushGateway gateway;
    private final AppDevices devices;
    private final AppGateway app;
    private final ObjectMapper json;
    private final Words words;
    private final ShopTranslator translator;

    public PushSender(JdbcTemplate jdbc, PushSubscriptionStore subscriptions, PushGateway gateway,
                      AppDevices devices, AppGateway app, ObjectMapper json, Words words, ShopTranslator translator) {
        this.jdbc = jdbc;
        this.subscriptions = subscriptions;
        this.gateway = gateway;
        this.devices = devices;
        this.app = app;
        this.json = json;
        this.words = words;
        this.translator = translator;
    }

    @Scheduled(fixedDelayString = "${app.push.interval-ms:30000}", initialDelayString = "${app.push.interval-ms:30000}")
    public void sendDue() {
        try {
            // A message for everyone may have to be translated first. Nobody's order news waits for that.
            claimDue().stream().sorted(Comparator.comparing(Due::isForTranslation))
                    .forEach(due -> deliver(due.message(), due.isForTranslation()));
        } catch (RuntimeException e) {
            log.error("Notifications could not be sent to browsers", e);
        }
    }

    @Scheduled(cron = "0 20 3 * * *")
    public void removeOld() {
        jdbc.update("DELETE FROM public.shop_notifications WHERE created_at < now() - interval '60 days'");
    }

    private record Due(PushMessage message, boolean byAdmin) {

        /** What the admin writes to one person is private: it is neither sent to Google nor kept in the public table. */
        boolean isForTranslation() {
            return byAdmin && message.userId() == null;
        }
    }

    /** Marked before sending: a restart may lose a message, but never sends one twice. */
    private List<Due> claimDue() {
        return jdbc.query("""
                UPDATE public.shop_notifications SET pushed_at = now() WHERE id IN (
                  SELECT id FROM public.shop_notifications
                  WHERE pushed_at IS NULL AND created_at > now() - interval '1 day'
                    AND (source = 'admin' OR kind IN ('order', 'review') OR user_id IS NOT NULL AND kind = 'info' OR created_at < now() - interval '3 minutes')
                  ORDER BY created_at LIMIT 100 FOR UPDATE SKIP LOCKED)
                RETURNING id::text, kind, title, body, link, image, item_id, user_id, source = 'admin'
                """, (row, index) -> new Due(new PushMessage(row.getString(1), row.getString(2), row.getString(3),
                row.getString(4), row.getString(5), row.getString(6), row.getString(7), row.getString(8)), row.getBoolean(9)));
    }

    private void deliver(PushMessage message, boolean isForTranslation) {
        List<AppPhone> phoneReceivers = app.isReady() ? devices.receiversOf(message) : List.of();
        List<PushSubscription> browserReceivers = subscriptions.receiversOf(message);
        Map<String, PushMessage> versions = new HashMap<>();
        Stream.concat(phoneReceivers.stream().map(AppPhone::language), browserReceivers.stream().map(PushSubscription::language))
                .distinct().forEach(language -> versions.put(language, translated(message, language, isForTranslation)));
        List<PushGateway.Result> phones = inBatches(phoneReceivers, phone -> app.send(phone, versions.get(phone.language())), devices::forget);
        List<PushGateway.Result> browsers = toBrowsers(browserReceivers, versions);
        jdbc.update("UPDATE public.shop_notifications SET sent_browsers = ?, sent_phones = ?, send_failures = ? WHERE id = ?::uuid",
                count(browsers, PushGateway.Result.SENT), count(phones, PushGateway.Result.SENT),
                count(browsers, PushGateway.Result.FAILED) + count(phones, PushGateway.Result.FAILED), message.id());
        log.info("Notification {} handed to {} browsers and {} phones", message.id(), browsers.size(), phones.size());
    }

    /** A message in English is better than none, so a problem with a language never holds one back. */
    private PushMessage translated(PushMessage message, String code, boolean isForTranslation) {
        try {
            if (isForTranslation) {
                Language.of(code).ifPresent(language -> translator.learn(language,
                        Stream.of(message.title(), message.body()).filter(Objects::nonNull).toList()));
            }
            return message.translated(words.in(code));
        } catch (RuntimeException e) {
            log.error("Notification {} goes out in English instead of {}", message.id(), code, e);
            return message;
        }
    }

    private List<PushGateway.Result> toBrowsers(List<PushSubscription> receivers, Map<String, PushMessage> versions) {
        Map<String, byte[]> contents = new HashMap<>();
        versions.forEach((language, message) -> contents.put(language, write(message)));
        return inBatches(receivers, receiver -> gateway.send(receiver, contents.get(receiver.language())),
                receiver -> subscriptions.forget(receiver.endpoint()));
    }

    /** Addresses that no longer exist are forgotten on the way. */
    private static <T> List<PushGateway.Result> inBatches(List<T> receivers,
            Function<T, CompletableFuture<PushGateway.Result>> send, Consumer<T> forget) {
        List<PushGateway.Result> results = new ArrayList<>();
        for (int start = 0; start < receivers.size(); start += BATCH) {
            List<T> batch = receivers.subList(start, Math.min(receivers.size(), start + BATCH));
            List<CompletableFuture<PushGateway.Result>> sent = batch.stream().map(send).toList();
            for (int i = 0; i < batch.size(); i++) {
                PushGateway.Result result = sent.get(i).join();
                if (result == PushGateway.Result.GONE) {
                    forget.accept(batch.get(i));
                }
                results.add(result);
            }
        }
        return results;
    }

    private static int count(List<PushGateway.Result> results, PushGateway.Result wanted) {
        return (int) results.stream().filter(wanted::equals).count();
    }

    private byte[] write(PushMessage message) {
        Map<String, String> content = new LinkedHashMap<>();
        content.put("id", message.id());
        content.put("title", message.title());
        content.put("body", message.body());
        content.put("link", message.link());
        content.put("kind", message.kind());
        content.put("image", message.image());
        try {
            byte[] bytes = json.writeValueAsBytes(content);
            if (bytes.length <= MAX_BYTES) {
                return bytes;
            }
            content.remove("image");
            return json.writeValueAsBytes(content);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("A notification could not be written", e);
        }
    }
}
