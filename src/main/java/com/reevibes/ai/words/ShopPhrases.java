package com.reevibes.ai.words;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.util.DigestUtils;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.TreeMap;

/** Translated product and homepage texts. The app and the website read the same table. */
@Repository
public class ShopPhrases {

    private static final TypeReference<Map<String, String>> PHRASES = new TypeReference<>() {
    };

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public ShopPhrases(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    Map<String, String> of(Language language) {
        return jdbc.query("SELECT phrases::text FROM public.shop_phrases WHERE lang = ?",
                (row, index) -> read(row.getString(1)), language.code()).stream().findFirst().orElse(Map.of());
    }

    /** Added in the database itself, so that two servers running at once during an update lose nothing. */
    void add(Language language, Map<String, String> fresh) {
        if (fresh.isEmpty()) {
            return;
        }
        Map<String, String> all = new TreeMap<>(of(language));
        all.putAll(fresh);
        String version = DigestUtils.md5DigestAsHex(write(all).getBytes(StandardCharsets.UTF_8));
        jdbc.update("""
                INSERT INTO public.shop_phrases (lang, version, phrases) VALUES (?, ?, ?::jsonb)
                ON CONFLICT (lang) DO UPDATE SET phrases = shop_phrases.phrases || excluded.phrases,
                  version = excluded.version, updated_at = now()
                """, language.code(), version, write(fresh));
    }

    private Map<String, String> read(String saved) {
        try {
            return json.readValue(saved, PHRASES);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("The translated texts could not be read", e);
        }
    }

    private String write(Map<String, String> phrases) {
        try {
            return json.writeValueAsString(phrases);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("The translated texts could not be written", e);
        }
    }
}
