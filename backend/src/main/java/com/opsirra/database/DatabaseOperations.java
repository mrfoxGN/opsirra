package com.opsirra.database;

import com.opsirra.database.DatabaseDiagnostics.*;
import java.util.List;
import java.util.Set;

/** Trusted adapter output definitions, independent of targets, credentials and diagnostic results. */
public interface DatabaseOperations {
    record Column(String key, Kind kind, Unit unit) {}
    record Definition(Capability capability, String operation, Scope scope, List<Column> columns,
                      Set<StateCode> states, boolean statsReset) {
        public Definition {
            columns = List.copyOf(columns);
            states = Set.copyOf(states);
        }
    }

    Descriptor descriptor();
    List<Definition> definitions();
}
