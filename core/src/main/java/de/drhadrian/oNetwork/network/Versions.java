package de.drhadrian.oNetwork.network;

import com.velocitypowered.api.network.ProtocolVersion;

import java.util.HashMap;
import java.util.Map;
import java.util.OptionalInt;

/** Minecraft version names ("26.3", "26.1.2") → protocol numbers, from Velocity's own {@link ProtocolVersion} table. */
public final class Versions {

    private static final Map<String, Integer> BY_NAME = new HashMap<>();

    static {
        for (final ProtocolVersion version : ProtocolVersion.values()) {
            if (version.isUnknown() || version.isLegacy()) {
                continue;
            }
            for (final String name : version.getVersionsSupportedBy()) {
                BY_NAME.putIfAbsent(name, version.getProtocol());
            }
        }
    }

    private Versions() {
    }

    public static OptionalInt protocol(final String name) {
        final Integer protocol = BY_NAME.get(name);
        return protocol == null ? OptionalInt.empty() : OptionalInt.of(protocol);
    }
}
