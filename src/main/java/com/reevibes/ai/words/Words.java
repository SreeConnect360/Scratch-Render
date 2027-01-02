package com.reevibes.ai.words;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import java.util.function.UnaryOperator;

/** Says the server's own messages in the language of the person who gets them. */
@Component
public class Words {

    /** Fixed messages; the app has the same files in assets/words. */
    private final Map<Language, Map<String, String>> fixed = new EnumMap<>(Language.class);
    /** Texts of the shop that were translated by hand, for a start without Gemini. */
    private final Map<Language, Map<String, String>> starters = new EnumMap<>(Language.class);
    private final ShopPhrases shop;

    public Words(ShopPhrases shop, ObjectMapper json) {
        this.shop = shop;
        for (Language language : Language.values()) {
            fixed.put(language, read(json, "words/" + language.code() + ".json"));
            starters.put(language, read(json, "words/shop/" + language.code() + ".json"));
        }
    }

    Map<String, String> fixed(Language language) {
        return fixed.get(language);
    }

    Map<String, String> starters(Language language) {
        return starters.get(language);
    }

    /** Translates texts to this language; for English it changes nothing. */
    public UnaryOperator<String> in(String code) {
        return Language.of(code).<UnaryOperator<String>>map(language -> {
            Map<String, String> phrases = new HashMap<>(shop.of(language));
            phrases.putAll(fixed.get(language));
            return new PhraseBook(phrases)::say;
        }).orElse(UnaryOperator.identity());
    }

    private static Map<String, String> read(ObjectMapper json, String file) {
        try (InputStream content = new ClassPathResource(file).getInputStream()) {
            return json.readValue(content, new TypeReference<>() {
            });
        } catch (IOException e) {
            throw new UncheckedIOException("The words in " + file + " could not be read", e);
        }
    }
}
