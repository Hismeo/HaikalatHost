package com.haikalat.host.minecraft.model;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LabelCacheTest {
    @Test void layoutSurvivesOnlyTheSameAtlasLanguageScaleAndWidth() {
        var cache = new LabelCache<String>(32);
        Object face = new Object(), atlas = new Object(), language = new Object();
        cache.update(face, atlas, language, 2);
        cache.put("abc", 128, "line");
        cache.update(face, atlas, language, 2);
        assertEquals("line", cache.get("abc", 128));
        assertNull(cache.get("abc", 160));
        cache.update(face, atlas, language, 3);
        assertNull(cache.get("abc", 128));
        cache.put("abc", 128, "line");
        cache.update(face, atlas, new Object(), 3);
        assertNull(cache.get("abc", 128));
        cache.update(face, atlas, language, 2);
        cache.put("abc", 128, "line");
        cache.update(new Object(), atlas, language, 2);
        assertNull(cache.get("abc", 128));
        cache.update(face, atlas, language, 2);
        cache.put("abc", 128, "line");
        cache.update(face, new Object(), language, 2);
        assertNull(cache.get("abc", 128));
    }

    @Test void changingCountsAndHashCollisionsCannotReuseAnotherMeasurement() {
        var cache = new LabelCache<Integer>(2);
        cache.put("64", 0, 12);
        assertNull(cache.get("6", 0));
        assertEquals(12, cache.get("64", 0));
        cache.put("Aa", 0, 9);
        assertNull(cache.get("BB", 0));
        cache.put("BB", 0, 10);
        assertNull(cache.get("Aa", 0));
        assertEquals(10, cache.get("BB", 0));
    }

    @Test void onlyUnstyledLeafLiteralsAreEligible() {
        var plain = Component.literal("状态");
        assertEquals("状态", LabelCache.literal(plain));
        assertNull(LabelCache.literal(plain.append(" 95%")));
        assertNull(LabelCache.literal(Component.literal("状态").withStyle(ChatFormatting.BOLD)));
        assertNull(LabelCache.literal(Component.translatable("options.language")));
        assertNull(LabelCache.literal(FormattedText.of("external")));
    }
}
