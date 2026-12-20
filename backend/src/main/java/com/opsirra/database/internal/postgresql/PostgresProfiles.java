package com.opsirra.database.internal.postgresql;

import com.opsirra.shared.Identifier;
import java.net.*;
import java.util.*;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "opsirra.database.postgresql", ignoreUnknownFields = false)
record PostgresProfiles(Map<String, Profile> profiles) {
    PostgresProfiles {
        profiles = profiles == null ? Map.of() : Map.copyOf(profiles);
    }

    // A single pinned IPv4 address. No URL, DNS, service file, or driver properties from the caller.
    record Profile(String environment, String address, int port, String database, String user,
                   String credentialRef, String caRef) {
        boolean valid() {
            if (environment == null || !environment.matches(Identifier.VALID) || address == null ||
                    port < 1 || port > 65535 || database == null || !database.matches("[a-z][a-z0-9_]{0,62}")
                    || database.equals("opsirra") || user == null || !user.matches("opsirra_diag(_[a-z0-9_]{1,48})?")
                    || !reference(credentialRef) || !reference(caRef) || caRef.equals(credentialRef)) return false;
            if (!address.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}")) return false;
            try {
                InetAddress ip = InetAddress.getByName(address);
                return ip.getHostAddress().equals(address) && (ip.isSiteLocalAddress() ||
                        ("lab".equals(environment) && address.equals("127.0.0.1")));
            } catch (UnknownHostException e) {
                return false;
            }
        }
    }

    static boolean reference(String ref) {
        return ref != null && ref.matches("[A-Z][A-Z0-9_]{0,63}");
    }
}
