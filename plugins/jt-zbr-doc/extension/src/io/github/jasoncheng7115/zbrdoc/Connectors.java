package io.github.jasoncheng7115.zbrdoc;

import java.util.Map;

/** Registered connectors by settings type. Version 1: WOPI only. */
final class Connectors {

    private static final Map<String, Connector> ALL = Map.of("wopi", new WopiConnector());

    private Connectors() {
    }

    static boolean known(String type) {
        return type != null && ALL.containsKey(type);
    }

    static Connector get(String type) {
        return ALL.get(type);
    }

    static Iterable<Connector> all() {
        return ALL.values();
    }
}
