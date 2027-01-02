package com.reevibes.ai.words;

import com.reevibes.ai.service.SyncService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The admin writes products and the homepage in English. Soon after every save, this fills in what is missing in the
 * other languages. Translations that are already there are never changed, so corrections made by hand stay.
 */
@Service
public class ShopTranslator {

    private static final Logger log = LoggerFactory.getLogger(ShopTranslator.class);
    private static final int TEXTS_AT_ONCE = 40;
    /** Long answers are cut off in the middle. */
    private static final int LETTERS_AT_ONCE = 4_000;
    private static final Duration LOOK_AGAIN_AFTER = Duration.ofMinutes(30);
    /** After a refusal, for example because the free amount of the day is used up. */
    private static final Duration REST = Duration.ofMinutes(30);
    /** A text that never gets a usable answer must not be paid for again and again. */
    private static final int MOST_TRIES = 3;

    private final ShopTexts texts;
    private final ShopPhrases phrases;
    private final Words words;
    private final GeminiTranslator gemini;
    private final SyncService changes;
    private long seenVersion;
    private Instant lastLook = Instant.EPOCH;
    private final Map<String, Integer> triesWithoutResult = new ConcurrentHashMap<>();
    private volatile Instant restUntil = Instant.EPOCH;
    private volatile boolean toldAboutKey;

    public ShopTranslator(ShopTexts texts, ShopPhrases phrases, Words words, GeminiTranslator gemini, SyncService changes) {
        this.texts = texts;
        this.phrases = phrases;
        this.words = words;
        this.gemini = gemini;
        this.changes = changes;
    }

    /** Looks at once after a save in the admin pages, and every half hour for what did not work before. */
    @Scheduled(initialDelayString = "${app.translation.interval-ms:20000}", fixedDelayString = "${app.translation.interval-ms:20000}")
    public void translateChanges() {
        long version = changes.getVersion();
        if (version == seenVersion && Instant.now().isBefore(lastLook.plus(LOOK_AGAIN_AFTER))) {
            return;
        }
        seenVersion = version;
        lastLook = Instant.now();
        try {
            Set<String> shop = texts.all();
            for (Language language : Language.values()) {
                learn(language, shop);
            }
        } catch (RuntimeException e) {
            log.error("New shop texts could not be translated", e);
        }
    }

    /** Translates what nobody translated yet. What fails stays in English and is tried again later. */
    public void learn(Language language, Collection<String> english) {
        addStarters(language, missing(language, english));
        List<String> missing = missing(language, english).stream()
                .filter(text -> triesWithoutResult.getOrDefault(keyOf(language, text), 0) < MOST_TRIES).toList();
        if (missing.isEmpty() || !hasKey(missing.size())) {
            return;
        }
        for (List<String> some : inBatches(missing)) {
            if (Instant.now().isBefore(restUntil)) {
                return;
            }
            try {
                Map<String, String> fresh = gemini.translate(language, some);
                phrases.add(language, fresh);
                some.stream().filter(text -> !fresh.containsKey(text))
                        .forEach(text -> triesWithoutResult.merge(keyOf(language, text), 1, Integer::sum));
                log.info("{} of {} new texts are now in {}", fresh.size(), some.size(), language.englishName());
            } catch (GeminiTranslator.Unavailable e) {
                restUntil = Instant.now().plus(REST);
                log.warn("New texts stay in English instead of {} for now: {}", language.englishName(), e.getMessage());
            }
        }
    }

    private static List<List<String>> inBatches(List<String> texts) {
        List<List<String>> batches = new ArrayList<>();
        int letters = LETTERS_AT_ONCE;
        for (String text : texts) {
            letters += text.length();
            if (letters > LETTERS_AT_ONCE || batches.get(batches.size() - 1).size() == TEXTS_AT_ONCE) {
                batches.add(new ArrayList<>());
                letters = text.length();
            }
            batches.get(batches.size() - 1).add(text);
        }
        return batches;
    }

    /** What was translated by hand is not asked for again. */
    private void addStarters(Language language, List<String> missing) {
        Map<String, String> known = new HashMap<>();
        words.starters(language).forEach((text, translation) -> known.put(plain(text), translation));
        phrases.add(language, missing.stream().filter(text -> known.containsKey(plain(text)))
                .collect(Collectors.toMap(text -> text, text -> known.get(plain(text)))));
    }

    private List<String> missing(Language language, Collection<String> english) {
        Set<String> known = Stream.concat(words.fixed(language).keySet().stream(), phrases.of(language).keySet().stream())
                .map(ShopTranslator::plain).collect(Collectors.toSet());
        List<String> missing = new ArrayList<>();
        for (String text : english) {
            if (text != null && !text.isBlank() && known.add(plain(text))) {
                missing.add(text);
            }
        }
        return missing;
    }

    private static String keyOf(Language language, String text) {
        return language.code() + ':' + plain(text);
    }

    private boolean hasKey(int waiting) {
        if (!gemini.isReady() && !toldAboutKey) {
            toldAboutKey = true;
            log.warn("{} shop texts are only in English. Set GEMINI_API_KEY on Render to have them translated.", waiting);
        }
        return gemini.isReady();
    }

    private static String plain(String text) {
        return text.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }
}
