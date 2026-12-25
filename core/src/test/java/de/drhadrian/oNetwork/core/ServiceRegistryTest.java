package de.drhadrian.oNetwork.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServiceRegistryTest {

    interface Greeter {
        String greet();
    }

    @Test
    void servicesAreTypedAndBelongToTheirModule() {
        final ServiceRegistry registry = new ServiceRegistry();
        final Greeter greeter = () -> "hi";
        registry.provide("a", Greeter.class, greeter);
        assertEquals("hi", registry.get(Greeter.class).orElseThrow().greet());
        assertThrows(IllegalStateException.class, () -> registry.provide("b", Greeter.class, () -> "other"));
        registry.removeAll("b");
        assertTrue(registry.get(Greeter.class).isPresent());
        registry.removeAll("a");
        assertTrue(registry.get(Greeter.class).isEmpty());
    }
}
