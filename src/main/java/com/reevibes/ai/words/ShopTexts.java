package com.reevibes.ai.words;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Every English text shoppers see that the admin wrote: products, homepage and collections. Brand names, product codes,
 * links and prices are not texts.
 */
@Component
class ShopTexts {

    private static final Logger log = LoggerFactory.getLogger(ShopTexts.class);
    private static final List<String> PRODUCT_TEXTS = List.of("name", "description", "details", "overview_title",
            "category", "type", "color", "material", "fabric", "gender");
    /** What the homepage editor calls its texts. Everything else there is a setting, a link or a picture. */
    private static final Set<String> HOMEPAGE_TEXTS = Set.of("title", "subtitle", "text", "heading", "label", "name",
            "description", "aboutText", "button", "buttonText", "cta", "ctaText", "eyebrow", "body", "caption",
            "tagline", "linkText", "primaryButtonText", "secondaryButtonText");
    private static final Pattern WORDS = Pattern.compile("\\p{IsLatin}{2}");
    private static final Pattern NOT_WORDS = Pattern.compile(
            "(https?:|data:|/|#|rgb).*|\\S+@\\S+|[A-Z0-9]+[-_][A-Z0-9_-]+", Pattern.DOTALL);
    private static final Pattern MARKS = Pattern.compile("[*#_]+");
    private static final int LONGEST_LABEL = 40;

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    ShopTexts(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    Set<String> all() {
        Set<String> texts = new LinkedHashSet<>();
        Set<String> brands = new LinkedHashSet<>();
        for (Map<String, Object> product : jdbc.queryForList("""
                SELECT name, description, details, overview_title, category, type, color, material, fabric, gender,
                       product_info, product_sections_json, house, brand
                FROM public.admin_product_catalog
                WHERE upper(coalesce(status, 'PUBLISHED')) = 'PUBLISHED' AND upper(coalesce(visibility, 'VISIBLE')) = 'VISIBLE'
                """)) {
            PRODUCT_TEXTS.forEach(column -> add(texts, (String) product.get(column)));
            addLines(texts, (String) product.get("product_info"));
            addAllIn(texts, tree((String) product.get("product_sections_json")));
            brands.add((String) product.get("house"));
            brands.add((String) product.get("brand"));
        }
        jdbc.queryForList("SELECT layout_json FROM public.homepage_layout WHERE id = 'published'", String.class)
                .forEach(layout -> addHomepage(texts, tree(layout), ""));
        jdbc.queryForList("SELECT name FROM public.product_buckets WHERE NOT coalesce(hidden, false)", String.class)
                .forEach(name -> add(texts, name));
        texts.removeAll(brands);
        return texts;
    }

    private static void add(Set<String> texts, String text) {
        String line = text == null ? "" : text.trim().replaceAll("\\s+", " ");
        if (WORDS.matcher(line).find() && !NOT_WORDS.matcher(line).matches()) {
            texts.add(line);
        }
    }

    /** "*Fabric : Pure linen*" holds two texts, the label and its value. */
    private static void addLines(Set<String> texts, String block) {
        if (block == null) {
            return;
        }
        for (String marked : block.split("\n")) {
            String line = MARKS.matcher(marked).replaceAll("").trim();
            int colon = line.indexOf(':');
            if (colon > 0 && colon < LONGEST_LABEL) {
                add(texts, line.substring(0, colon));
                add(texts, line.substring(colon + 1));
            } else {
                add(texts, line);
            }
        }
    }

    private static void addAllIn(Set<String> texts, JsonNode node) {
        if (node.isTextual()) {
            addLines(texts, node.asText());
        }
        node.forEach(child -> addAllIn(texts, child));
    }

    private static void addHomepage(Set<String> texts, JsonNode node, String key) {
        if (node.isTextual() && HOMEPAGE_TEXTS.contains(key)) {
            add(texts, node.asText());
        }
        if (node.isObject()) {
            node.fields().forEachRemaining(field -> addHomepage(texts, field.getValue(), field.getKey()));
        } else {
            node.forEach(child -> addHomepage(texts, child, key));
        }
    }

    private JsonNode tree(String saved) {
        try {
            return json.readTree(saved == null || saved.isBlank() ? "[]" : saved);
        } catch (JsonProcessingException e) {
            log.warn("A saved part of the shop is not readable and stays in English: {}", e.getMessage());
            return json.createArrayNode();
        }
    }
}
