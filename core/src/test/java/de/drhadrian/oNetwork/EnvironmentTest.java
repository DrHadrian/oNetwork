package de.drhadrian.oNetwork;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class EnvironmentTest {

    @Test
    void thePropertyWinsOverTheVariableAndBlankMeansNone() {
        assertEquals("staging", ONetworkCore.environment("staging", "production"));
        assertEquals("production", ONetworkCore.environment(null, "Production "));
        assertEquals("production", ONetworkCore.environment(" ", "production"));
        assertEquals("", ONetworkCore.environment(null, null));
    }
}
