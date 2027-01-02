package com.reevibes.ai.words;

import java.util.Arrays;
import java.util.Optional;

/** The languages of the shop besides English. */
public enum Language {

    HINDI("hi", "Hindi", Character.UnicodeScript.DEVANAGARI),
    TELUGU("te", "Telugu", Character.UnicodeScript.TELUGU),
    TAMIL("ta", "Tamil", Character.UnicodeScript.TAMIL),
    KANNADA("kn", "Kannada", Character.UnicodeScript.KANNADA),
    MALAYALAM("ml", "Malayalam", Character.UnicodeScript.MALAYALAM);

    public static final String ENGLISH = "en";

    private final String code;
    private final String englishName;
    private final Character.UnicodeScript script;

    Language(String code, String englishName, Character.UnicodeScript script) {
        this.code = code;
        this.englishName = englishName;
        this.script = script;
    }

    public String code() {
        return code;
    }

    public String englishName() {
        return englishName;
    }

    /** Empty for English and for anything the shop does not speak. */
    public static Optional<Language> of(String code) {
        return Arrays.stream(values()).filter(language -> language.code.equals(code)).findFirst();
    }

    /** What a phone or browser sent, as it may be stored. */
    public static String codeOf(String sent) {
        return of(sent).map(Language::code).orElse(ENGLISH);
    }

    boolean isWrittenIn(String text) {
        return text.codePoints().anyMatch(letter -> Character.UnicodeScript.of(letter) == script);
    }
}
