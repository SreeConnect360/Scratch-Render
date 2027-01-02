package com.reevibes.ai.words;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * English texts and what they are in another language. A text may have places such as {name}: then whatever stands there
 * is looked up as well, so "Price drop: Linen shirt" is found from "Price drop: {name}" and "Linen shirt". {count} stands
 * for a number only. The app and the website have the same rules (phrase_book.dart and phrase-book.ts).
 */
final class PhraseBook {

    private static final Pattern PLACE = Pattern.compile("\\{(\\w+)}");
    private static final int DEEPEST = 3;
    /** Fewer fixed letters than this also fit sentences that mean something else: "Order {name}", "Order on its way". */
    private static final int VAGUE = 10;
    private static final Pattern GOES_ON = Pattern.compile("^[a-z]");

    private final Map<String, String> exact = new HashMap<>();
    private final List<Form> forms = new ArrayList<>();

    PhraseBook(Map<String, String> phrases) {
        phrases.forEach((english, translation) -> {
            exact.put(plain(english), translation);
            if (PLACE.matcher(english).find()) {
                forms.add(Form.of(english, translation));
            }
        });
        // The one with the most fixed words is tried first.
        forms.sort(Comparator.comparingInt(Form::weight).reversed());
    }

    /** The text itself when this book does not know it. */
    String say(String english) {
        return english == null ? null : find(english, 0).orElse(english);
    }

    private Optional<String> find(String english, int depth) {
        String known = exact.get(plain(english));
        if (known != null || depth > DEEPEST) {
            return Optional.ofNullable(known);
        }
        return forms.stream().map(form -> form.translate(english.trim(), part -> find(part, depth + 1)))
                .flatMap(Optional::stream).findFirst();
    }

    private static String plain(String text) {
        return text.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    private record Form(List<String> names, Pattern pattern, String translation, int weight) {

        static Form of(String english, String translation) {
            List<String> names = new ArrayList<>();
            StringBuilder pattern = new StringBuilder();
            Matcher place = PLACE.matcher(english);
            int end = 0;
            int weight = 0;
            while (place.find()) {
                pattern.append(Pattern.quote(english.substring(end, place.start()))).append("count".equals(place.group(1)) ? "(\\d[\\d,]*)" : "(.+?)");
                weight += place.start() - end;
                names.add(place.group(1));
                end = place.end();
            }
            pattern.append(Pattern.quote(english.substring(end)));
            return new Form(names, Pattern.compile(pattern.toString(), Pattern.CASE_INSENSITIVE | Pattern.DOTALL),
                    translation, weight + english.length() - end);
        }

        Optional<String> translate(String text, Function<String, Optional<String>> say) {
            Matcher found = pattern.matcher(text);
            if (!found.matches()) {
                return Optional.empty();
            }
            List<String> parts = new ArrayList<>();
            for (int index = 1; index <= names.size(); index++) {
                Optional<String> said = say.apply(found.group(index));
                if (said.isEmpty() && weight < VAGUE && GOES_ON.matcher(found.group(index)).find()) {
                    return Optional.empty();
                }
                parts.add(said.orElse(found.group(index)));
            }
            return Optional.of(PLACE.matcher(translation).replaceAll(place -> {
                int index = names.indexOf(place.group(1));
                return Matcher.quoteReplacement(index < 0 ? place.group() : parts.get(index));
            }));
        }
    }
}
