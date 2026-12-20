package com.opsirra.database.internal.mysql;

import com.opsirra.database.internal.*;
import com.opsirra.shared.Identifier;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix="opsirra.database.mysql", ignoreUnknownFields=false)
record MySqlProfiles(Map<String, Profile> profiles) {
    MySqlProfiles { profiles = profiles == null ? Map.of() : Map.copyOf(profiles); }

    record Profile(String environment, String address, int port, String user, String credentialRef,
                   String trustStoreRef, String trustPasswordRef) {
        boolean valid() {
            return environment != null && environment.matches(Identifier.VALID)
                    && address != null && DiagnosticDestination.allowed(environment,address)
                    && port > 0 && port <= 65535 && user != null && user.matches("opsirra_diag(_[a-z0-9_]{1,19})?")
                    && Secrets.reference(credentialRef) && Secrets.reference(trustStoreRef)
                    && Secrets.reference(trustPasswordRef) && !credentialRef.equals(trustStoreRef)
                    && !credentialRef.equals(trustPasswordRef) && !trustPasswordRef.equals(trustStoreRef);
        }
    }
}
