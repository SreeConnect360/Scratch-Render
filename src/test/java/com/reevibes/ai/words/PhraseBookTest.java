package com.reevibes.ai.words;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class PhraseBookTest {

    private final PhraseBook book = new PhraseBook(Map.of(
            "Linen shirt", "లినెన్ షర్ట్",
            "Price drop: {name}", "ధర తగ్గింది: {name}",
            "{a} for order {b} was sent back to {c}.", "ఆర్డర్ {b} కోసం {a}, {c}కి పంపాం.",
            "your bank", "మీ బ్యాంక్",
            "{price} instead of {old}.", "{old} బదులు {price}."));

    @Test
    void findsATextWhateverItsCapitalsAndSpaces() {
        assertThat(book.say("  linen   SHIRT ")).isEqualTo("లినెన్ షర్ట్");
    }

    @Test
    void translatesWhatStandsInThePlacesToo() {
        assertThat(book.say("Price drop: Linen shirt")).isEqualTo("ధర తగ్గింది: లినెన్ షర్ట్");
        assertThat(book.say("₹1,200 for order ORD-7 was sent back to your bank.")).isEqualTo("ఆర్డర్ ORD-7 కోసం ₹1,200, మీ బ్యాంక్కి పంపాం.");
    }

    @Test
    void keepsSignsThatMeanSomethingToARegularExpression() {
        assertThat(book.say("$5 \\1 instead of ₹9.")).isEqualTo("₹9 బదులు $5 \\1.");
    }

    @Test
    void leavesUnknownTextsAlone() {
        assertThat(book.say("Nobody wrote this")).isEqualTo("Nobody wrote this");
        assertThat(new PhraseBook(Map.of("Order {id}", "ఆర్డర్ {id}")).say("Order on its way")).isEqualTo("Order on its way");
        assertThat(book.say(null)).isNull();
    }
}
