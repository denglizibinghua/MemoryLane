package com.memorylane.retrieval;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class HybridRankerTest {

    record Item(long id, String name) {}

    @Test
    void preservesRrfOrderAndTracksSources() {
        Item a = new Item(1, "A"), b = new Item(2, "B"), c = new Item(3, "C"), d = new Item(4, "D");
        List<HybridRanker.RankedResult<Item>> fused = HybridRanker.fuse(
                List.of(a, b, c), List.of(b, c, d), Item::id, 10);

        assertEquals(List.of(2L, 3L, 1L, 4L), fused.stream().map(r -> r.item().id()).toList());
        assertEquals(Set.of("fulltext", "semantic"), fused.get(0).sources());
        assertEquals(Set.of("fulltext", "semantic"), fused.get(1).sources());
        assertEquals(Set.of("fulltext"), fused.get(2).sources());
        assertEquals(Set.of("semantic"), fused.get(3).sources());
        assertTrue(fused.get(0).score() > fused.get(1).score());
    }
}
