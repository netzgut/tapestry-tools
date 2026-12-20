package net.netzgut.eclipse.tapestry.internal.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class LibraryMappingsTest {

    private static final long NOW = 10_000_000;

    @ParameterizedTest(name = "read {0} ms ago, refresh {1}: {2}")
    @CsvSource({ //
                 "-1,     false, true",  // never read
                 "-1,     true,  true",
                 "1000,   false, false", // fresh
                 "1000,   true,  false", // just read: reading again finds nothing new
                 "30000,  true,  true",  // old enough for a refresh
                 "299000, false, false",
                 "301000, false, true" }) // expired
    void readsAgainWhenExpiredOrRefreshedAfterAWhile(long age, boolean refresh, boolean expected) {
        // ARRANGE
        long readAt = -1;
        if (age >= 0) {
            readAt = NOW - age;
        }

        // ACT
        boolean needsReading = LibraryMappings.needsReading(readAt, refresh, NOW);

        // ASSERT
        assertEquals(expected, needsReading);
    }
}
