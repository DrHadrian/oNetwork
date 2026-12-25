package de.drhadrian.oNetwork;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/** velocity-plugin.json, generated from @Plugin, names the right id, main class, version and author. */
class DescriptorTest {

    @Test
    void theDescriptorIsGeneratedFromThePluginAnnotation() throws Exception {
        try (InputStream in = DescriptorTest.class.getClassLoader().getResourceAsStream("velocity-plugin.json")) {
            assertNotNull(in, "velocity-plugin.json is missing: the annotation processor didn't run");
            final JsonObject json = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
            assertEquals("onetwork", json.get("id").getAsString());
            assertEquals("oNetwork", json.get("name").getAsString());
            assertEquals(ONetworkPlugin.class.getName(), json.get("main").getAsString());
            assertEquals(BuildConstants.VERSION, json.get("version").getAsString());
            assertEquals("DrHadrian", json.getAsJsonArray("authors").get(0).getAsString());
        }
    }
}
