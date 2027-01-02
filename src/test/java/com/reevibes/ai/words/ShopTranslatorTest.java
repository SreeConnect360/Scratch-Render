package com.reevibes.ai.words;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.reevibes.ai.ApiTestBase;
import com.reevibes.ai.push.PushGateway;
import com.reevibes.ai.push.PushSender;
import com.reevibes.ai.service.SyncService;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BinaryOperator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** What the admin writes in English arrives in the other languages, with a stand-in for Google's Gemini. */
class ShopTranslatorTest extends ApiTestBase {

    private static final String BROWSER_KEY = "BCVxsr7N_eNgVRqvHtD0zTZsEc6-VV-JvLexhqUzORcxaOzi6-AYWXvTBHm4bjyPjs7Vd8pZGH6SRpkNtoIAiw4";
    private static final String BROWSER_SECRET = "BTBZMqHH6r4Tts7J_aSIgg";

    @Autowired private ShopPhrases phrases;
    @Autowired private ShopTexts texts;
    @Autowired private Words words;
    @Autowired private PushSender sender;
    @Autowired private ApplicationContext context;

    private final List<String> asked = new CopyOnWriteArrayList<>();
    private final List<String> modelsAsked = new CopyOnWriteArrayList<>();
    private static final Map<String, String> OWN_NAMES = Map.of("Hindi", "हिन्दी", "Telugu", "తెలుగు", "Tamil", "தமிழ்",
            "Kannada", "ಕನ್ನಡ", "Malayalam", "മലയാളം");
    private BinaryOperator<String> answerTo = (language, english) -> OWN_NAMES.get(language) + " " + english;
    private String switchedOff = "none";
    private HttpServer google;
    private SyncService changes;

    @BeforeEach
    void startGoogle() throws IOException {
        jdbc.update("delete from shop_phrases");
        jdbc.update("delete from admin_product_catalog");
        jdbc.update("delete from homepage_layout");
        jdbc.update("delete from product_buckets");
        google = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        google.createContext("/", this::answer);
        google.start();
        changes = new SyncService();
    }

    @AfterEach
    void stopGoogle() {
        google.stop(0);
    }

    @Test
    void translatesProductsHomepageAndCollectionsButNoBrandsCodesOrLinks() {
        addProduct("Linen shirt", "*#Care#*\\n*Wash : Cold water*\\n*SKU : RV-M-06*".replace("\\n", "\n"));
        jdbc.update("insert into product_buckets (id, name, hidden, display_order, product_ids) values ('b1', 'Weekend denim', false, 1, '[]'), ('b2', 'Secret', true, 2, '[]')");
        jdbc.update("insert into homepage_layout (id, layout_json, version) values ('published', ?, 1), ('draft', ?, 1)",
                "{\"hero\":{\"banners\":[{\"title\":\"Everyday essentials\",\"type\":\"Image Banner\",\"redirectUrl\":\"/collections\"}]},"
                        + "\"navigation\":{\"visibleItems\":[\"Logo\"]}}", "{\"hero\":{\"title\":\"Not published yet\"}}");

        translator("key").translateChanges();

        Map<String, String> telugu = phrases.of(Language.TELUGU);
        assertThat(telugu.keySet()).contains("Linen shirt", "Care", "Wash", "Cold water", "Weekend denim", "Everyday essentials")
                .doesNotContain("Kaveri House", "RV-M-06", "Secret", "Image Banner", "/collections", "Logo", "Not published yet");
        assertThat(telugu).containsEntry("Linen shirt", "తెలుగు Linen shirt");
    }

    @Test
    void asksOnlyForWhatIsNewAndKeepsEarlierTranslations() {
        addProduct("Linen shirt", null);
        phrases.add(Language.TELUGU, Map.of("Linen shirt", "లినెన్ షర్ట్"));
        ShopTranslator translator = translator("key");

        translator.translateChanges();
        assertThat(asked).filteredOn("Linen shirt"::equals).as("the four other languages").hasSize(4);
        assertThat(phrases.of(Language.TELUGU)).containsEntry("Linen shirt", "లినెన్ షర్ట్");

        asked.clear();
        translator.translateChanges();
        assertThat(asked).as("nothing was saved since").isEmpty();

        addProduct("Silk dress", null);
        changes.bumpVersion();
        translator.translateChanges();
        assertThat(asked).contains("Silk dress").doesNotContain("Linen shirt");
    }

    @Test
    void leavesAWrongAnswerInEnglish() {
        addProduct("Linen shirt", null);
        answerTo = (language, english) -> "Still English";
        translator("key").translateChanges();
        assertThat(phrases.of(Language.TELUGU)).isEmpty();

        answerTo = (language, english) -> "<b>" + OWN_NAMES.get(language) + "</b>";
        translator("key").translateChanges();
        assertThat(phrases.of(Language.TELUGU)).isEmpty();
    }

    @Test
    void stopsAskingForATextThatNeverWorksButKeepsANameAsItIs() {
        addProduct("Linen shirt", null);
        addProduct("Kaveri", null);
        answerTo = (language, english) -> "Kaveri".equals(english) ? english : "Still English";
        ShopTranslator translator = translator("key");
        for (int save = 0; save < 6; save++) {
            changes.bumpVersion();
            waitAMoment();
            translator.translateChanges();
        }
        assertThat(asked).filteredOn("Linen shirt"::equals).hasSize(3 * Language.values().length);
        assertThat(asked).filteredOn("Kaveri"::equals).hasSize(Language.values().length);
        assertThat(phrases.of(Language.TELUGU)).containsOnlyKeys("Kaveri");
    }

    /** The version of the shop is the time of the last change. */
    private static void waitAMoment() {
        try {
            Thread.sleep(3);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    void takesTheNextModelWhenGoogleSwitchedOneOff() {
        addProduct("Linen shirt", null);
        switchedOff = "first";
        translator("key").translateChanges();
        assertThat(modelsAsked).contains("first", "second");
        assertThat(phrases.of(Language.TELUGU)).isNotEmpty();
    }

    @Test
    void usesTranslationsMadeByHandFirst() {
        addProduct("White Formal Shirt", null);
        addProduct("Linen shirt", null);
        translator(" ").translateChanges();
        for (Language language : Language.values()) {
            assertThat(phrases.of(language)).containsOnlyKeys("White Formal Shirt");
            assertThat(language.isWrittenIn(phrases.of(language).get("White Formal Shirt"))).isTrue();
        }
    }

    @Test
    void doesNothingWithoutAKey() {
        addProduct("Linen shirt", null);
        translator(" ").translateChanges();
        assertThat(modelsAsked).isEmpty();
        assertThat(phrases.of(Language.TELUGU)).isEmpty();
    }

    @Test
    void everyoneMayReadTranslationsButNobodyMayWriteThem() {
        phrases.add(Language.TELUGU, Map.of("Linen shirt", "లినెన్ షర్ట్"));
        assertThat(jdbc.queryForObject("select has_table_privilege('anon', 'public.shop_phrases', 'select')", Boolean.class)).isTrue();
        for (String right : List.of("insert", "update", "delete")) {
            assertThat(jdbc.queryForObject("select has_table_privilege('anon', 'public.shop_phrases', ?)", Boolean.class, right)).as(right).isFalse();
        }
    }

    @Test
    void theServersOwnDatabaseUserMayWriteThem() {
        jdbc.execute((Connection connection) -> {
            try (var statement = connection.createStatement()) {
                statement.execute("set role reevibes_server");
                statement.execute("insert into public.shop_phrases (lang, version, phrases) values ('te', '1', '{\"a\":\"b\"}')");
                statement.execute("update public.shop_phrases set version = '2' where lang = 'te'");
                statement.execute("reset role");
            }
            return null;
        });
        assertThat(jdbc.queryForObject("select version from public.shop_phrases where lang = 'te'", String.class)).isEqualTo("2");
    }

    @Test
    void restsAfterARefusalInsteadOfAskingAgainAndAgain() {
        addProduct("Linen shirt", null);
        switchedOff = "both";
        ShopTranslator translator = translator("key");
        translator.translateChanges();
        changes.bumpVersion();
        waitAMoment();
        translator.translateChanges();
        assertThat(modelsAsked).as("one try with each model").containsExactly("first", "second");
    }

    @Test
    void keepsAMessageToOnePersonPrivateAndSendsOneInEnglishWhenTranslatingFails() throws Exception {
        jdbc.update("delete from private.push_subscriptions");
        jdbc.update("delete from shop_notifications");
        Customer customer = signUp("private-message@example.com");
        subscribe(customer, "private", "te");
        when(pushGateway.send(any(), any())).thenReturn(CompletableFuture.completedFuture(PushGateway.Result.SENT));
        ShopTranslator broken = mock(ShopTranslator.class);
        doThrow(new IllegalStateException("no database")).when(broken).learn(any(), any());
        PushSender sender = context.getAutowireCapableBeanFactory().createBean(PushSender.class);
        ReflectionTestUtils.setField(sender, "translator", broken);

        jdbc.update("insert into shop_notifications (kind, title, body, link, source, user_id) values ('info', 'Your refund is late', 'Sorry', '/', 'admin', ?)", customer.id());
        sender.sendDue();
        verify(broken, never()).learn(any(), any());

        jdbc.update("insert into shop_notifications (kind, title, body, link, source) values ('info', 'For everyone', 'Hello', '/', 'admin')");
        sender.sendDue();
        verify(broken).learn(any(), any());
        verify(pushGateway, times(2)).send(any(), any());
    }

    @Test
    void writesANotificationInTheLanguageOfTheBrowser() throws Exception {
        jdbc.update("delete from private.push_subscriptions");
        jdbc.update("delete from shop_notifications");
        phrases.add(Language.TELUGU, Map.of("Linen shirt", "లినెన్ షర్ట్", "It is here", "ఇది వచ్చింది"));
        Customer telugu = signUp("reads-telugu@example.com");
        Customer english = signUp("reads-english@example.com");
        subscribe(telugu, "telugu", "te");
        subscribe(english, "english", "xx");
        when(pushGateway.send(any(), any())).thenReturn(CompletableFuture.completedFuture(PushGateway.Result.SENT));
        for (Customer customer : List.of(telugu, english)) {
            jdbc.update("insert into shop_notifications (kind, title, body, link, user_id) values ('info', 'Linen shirt', 'It is here', '/', ?)", customer.id());
        }

        sender.sendDue();

        ArgumentCaptor<byte[]> sent = ArgumentCaptor.forClass(byte[].class);
        verify(pushGateway, times(2)).send(any(), sent.capture());
        List<String> titles = new ArrayList<>();
        for (byte[] message : sent.getAllValues()) {
            titles.add(json.readTree(message).get("title").asText() + " | " + json.readTree(message).get("body").asText());
        }
        assertThat(titles).containsExactlyInAnyOrder("లినెన్ షర్ట్ | ఇది వచ్చింది", "Linen shirt | It is here");
    }

    private void subscribe(Customer customer, String name, String language) throws Exception {
        assertThat(post("/api/push/subscriptions", customer.token(), Map.of("endpoint", "https://fcm.googleapis.com/fcm/send/" + name,
                "p256dh", BROWSER_KEY, "auth", BROWSER_SECRET, "language", language)).status()).isEqualTo(200);
    }

    private ShopTranslator translator(String key) {
        String address = "http://127.0.0.1:" + google.getAddress().getPort() + "/";
        return new ShopTranslator(texts, phrases, words, new GeminiTranslator(json, key, address, List.of("first", "second")), changes);
    }

    private void addProduct(String name, String info) {
        jdbc.update("insert into admin_product_catalog (id, name, price, discount, status, visibility, in_stock, house, product_info) "
                + "values (?, ?, '100', 0, 'PUBLISHED', 'VISIBLE', true, 'Kaveri House', ?)", "t-" + name.hashCode(), name, info);
    }

    private void answer(HttpExchange exchange) throws IOException {
        String model = exchange.getRequestURI().getPath().replaceAll("^/|:.*$", "");
        modelsAsked.add(model);
        JsonNode request = json.readTree(exchange.getRequestBody());
        String task = request.at("/systemInstruction/parts/0/text").asText();
        String language = OWN_NAMES.keySet().stream().filter(name -> task.contains("to " + name + ".")).findFirst().orElseThrow();
        JsonNode question = json.readTree(request.at("/contents/0/parts/0/text").asText());
        boolean off = model.equals(switchedOff) || "both".equals(switchedOff);
        ObjectNode answers = json.createObjectNode();
        question.fields().forEachRemaining(field -> {
            if (!off) {
                asked.add(field.getValue().asText());
            }
            answers.put(field.getKey(), answerTo.apply(language, field.getValue().asText()));
        });
        String body = off ? "{\"error\":{\"message\":\"gone\"}}" : json.writeValueAsString(Map.of("candidates",
                List.of(Map.of("content", Map.of("parts", List.of(Map.of("text", "```json\n" + answers + "\n```")))))));
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(off ? 404 : 200, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
