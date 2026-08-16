package de.pdinklag.mcstats.web;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class WebserverOptionsTest {
    @Test
    void exposesTheValuesItWasGiven() {
        WebserverOptions options = new WebserverOptions("127.0.0.1", 8474, 4);
        assertEquals("127.0.0.1", options.getBindAddress());
        assertEquals(8474, options.getPort());
        assertEquals(4, options.getThreads());
    }

    @Test
    void allowsPortZeroForAnEphemeralPort() {
        assertEquals(0, new WebserverOptions("127.0.0.1", 0, 1).getPort());
    }

    @Test
    void rejectsInvalidValues() {
        assertThrows(IllegalArgumentException.class, () -> new WebserverOptions(null, 8474, 4));
        assertThrows(IllegalArgumentException.class, () -> new WebserverOptions("", 8474, 4));
        assertThrows(IllegalArgumentException.class, () -> new WebserverOptions("0.0.0.0", -1, 4));
        assertThrows(IllegalArgumentException.class, () -> new WebserverOptions("0.0.0.0", 65536, 4));
        assertThrows(IllegalArgumentException.class, () -> new WebserverOptions("0.0.0.0", 8474, 0));
    }
}
