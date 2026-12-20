package com.opsirra.database.internal;

import java.net.*;
import java.util.List;
import com.opsirra.database.DatabaseDiagnostics.*;
import com.opsirra.database.internal.DiagnosticsPort.Failure;

public final class DiagnosticDestination {
    private DiagnosticDestination() {}

    public static boolean allowed(String environment, String address) {
        if (!address.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}")) return false;
        try {
            InetAddress ip = InetAddress.getByName(address);
            return ip.getHostAddress().equals(address) && (ip.isSiteLocalAddress() ||
                    ("lab".equals(environment) && address.equals("127.0.0.1")));
        } catch (UnknownHostException e) {
            return false;
        }
    }

    public static void check(List<String> internalUrls, String host, int port, String database) {
        if (internalUrls.isEmpty()) throw invalid();
        for (String url : internalUrls) {
            if (!url.startsWith("jdbc:postgresql://")) throw invalid();
            try {
                URI uri = URI.create(url.substring(5));
                if (uri.getHost() == null || uri.getUserInfo() != null ||
                        uri.getPath() == null || uri.getPath().length() < 2 ||
                        uri.getPath().equals("/" + database)) throw invalid();
                if (port == (uri.getPort() < 0 ? 5432 : uri.getPort())) {
                    for (var address : InetAddress.getAllByName(uri.getHost()))
                        if (address.getHostAddress().equals(host)) throw invalid();
                }
            } catch (UnknownHostException | IllegalArgumentException rejected) {
                throw invalid();
            }
        }
    }

    private static Failure invalid() { return new Failure(Status.INVALID_CONFIGURATION, Reason.PROFILE); }
}
