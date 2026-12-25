package de.drhadrian.oNetwork.module.join;

import de.drhadrian.oNetwork.config.YamlFiles;
import de.drhadrian.oNetwork.config.YamlValues;
import de.drhadrian.oNetwork.testing.TestCore;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class JoinSettingsTest {

    @Test
    void theBundledConfigIsONetsSetup() {
        final YamlValues values = new YamlValues("join.yml", YamlFiles.values(TestCore.bundledConfig(new JoinModule())));
        final JoinSettings settings = JoinSettings.read(values);
        assertEquals(List.of(), values.problems());
        assertEquals(List.of(new JoinSettings.Target("m4u", "", false), new JoinSettings.Target("lobby", "", false)), settings.targets());
        assertEquals("lobby", settings.lastResort());
        assertEquals(Map.of(), settings.forcedHosts());
        assertEquals(Set.of("m4u", "lobby"), settings.servers());
    }

    @Test
    void forcedHostsAndBrokenEntriesAreRead() {
        final YamlValues values = new YamlValues("join.yml", YamlFiles.values("""
            targets:
              - server: m4u
                permission: onetwork.join.target.m4u
                when-unavailable: true
              - permission: forgot-the-server
              - lobby
            last-resort: ""
            forced-hosts:
              Events.O-Net.live:
                - server: events
              empty.o-net.live: []
            """));
        final JoinSettings settings = JoinSettings.read(values);
        assertEquals(List.of(new JoinSettings.Target("m4u", "onetwork.join.target.m4u", true)), settings.targets());
        assertEquals("", settings.lastResort());
        assertEquals(Map.of("events.o-net.live", List.of(new JoinSettings.Target("events", "", false))), settings.forcedHosts());
        assertEquals(List.of("targets[2]", "targets[1].server", "forced-hosts.empty.o-net.live"),
            values.problems().stream().map(p -> p.path()).toList());
    }

    @Test
    void noTargetsAtAllIsAProblem() {
        final YamlValues values = new YamlValues("join.yml", YamlFiles.values("targets: []"));
        assertEquals(List.of(), JoinSettings.read(values).targets());
        assertEquals("targets", values.problems().getFirst().path());
    }
}
