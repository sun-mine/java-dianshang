package cn.lili.knowledge;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class KnowledgeLibraryTest {
    @Test
    void offsetsIncludeWhitespaceAndDisambiguateRepeatedLines() {
        String body = "  白色  \r\n  \n　白色　\u2028黑色";
        var parts = KnowledgeLibrary.fragments(body);
        assertThat(parts).hasSize(3);
        assertThat(parts.get(0).start()).isEqualTo(2);
        assertThat(parts.get(1).start()).isGreaterThan(parts.get(0).end());
        for (var part : parts)
            assertThat(body.substring(part.start(), part.end())).isEqualTo(part.content().strip());
    }

    @Test
    void splitDoesNotBreakSupplementaryCharacters() {
        String body = "杯".repeat(449) + "🫖盖";
        var parts = KnowledgeLibrary.fragments(body);
        assertThat(parts).hasSize(2);
        assertThat(parts.get(1).content()).isEqualTo("🫖盖");
        assertThat(parts.get(1).start()).isEqualTo(449);
        assertThat(parts.get(1).end()).isEqualTo(body.length());
    }
}
