package com.opsirra.database.internal.postgresql;

import com.opsirra.database.internal.Budget;
import com.opsirra.database.internal.DiagnosticsPort.Failure;
import java.io.IOException;
import java.net.*;
import java.sql.*;
import java.util.*;
import javax.net.ssl.SSLException;
import static com.opsirra.database.DatabaseDiagnostics.*;
import static com.opsirra.database.DatabaseDiagnostics.Status.*;

record PostgresConnections(Secrets secrets, List<String> internalUrls) {
    void checkDestination(PostgresProfiles.Profile profile) {
        if (!profile.valid() || internalUrls.isEmpty()) throw invalid();
        for (String url : internalUrls) {
            if (!url.startsWith("jdbc:postgresql://")) throw invalid();
            try {
                URI uri = URI.create(url.substring(5));
                if (uri.getHost() == null || uri.getUserInfo() != null ||
                        uri.getPath() == null || uri.getPath().length() < 2 ||
                        uri.getPath().equals("/" + profile.database())) throw invalid();
                if (profile.port() == (uri.getPort() < 0 ? 5432 : uri.getPort())) {
                    for (var address : InetAddress.getAllByName(uri.getHost()))
                        if (address.getHostAddress().equals(profile.address())) throw invalid();
                }
            } catch (UnknownHostException | IllegalArgumentException rejected) {
                throw invalid();
            }
        }
    }

    private static Failure invalid() { return new Failure(INVALID_CONFIGURATION, Reason.PROFILE); }

    Connection open(PostgresProfiles.Profile profile, Budget budget) {
        budget.connect();
        checkDestination(profile);
        var properties = new Properties();
        try {
            properties.setProperty("user", profile.user());
            properties.setProperty("password", secrets.password(profile.credentialRef()));
            properties.setProperty("sslmode", "verify-full");
            properties.setProperty("sslrootcert", secrets.file(profile.caRef()).toString());
            properties.setProperty("sslcert", "");
            properties.setProperty("sslkey", "");
            properties.setProperty("gssEncMode", "disable");
            properties.setProperty("connectTimeout", "3");
            properties.setProperty("socketTimeout", "3");
            properties.setProperty("readOnly", "true");
            properties.setProperty("ApplicationName", "opsirra-diagnostics");
            properties.setProperty("options", "-c search_path=pg_catalog -c default_transaction_read_only=on " +
                    "-c statement_timeout=2000 -c lock_timeout=1500");
        } catch (IOException e) {
            throw invalid();
        }
        try {
            return DiagnosticSockets.open(profile, properties, budget);
        } catch (IOException | SQLException failure) {
            budget.check();
            throw classify(failure);
        } finally {
            properties.remove("password");
        }
    }

    static Failure classify(Exception error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof SSLException) return new Failure(INVALID_CONFIGURATION, Reason.TLS);
            if (cause instanceof SocketTimeoutException) return new Failure(TIMEOUT, Reason.DEADLINE);
        }
        if (error instanceof SQLException sql && sql.getSQLState() != null) {
            var state = sql.getSQLState();
            if (state.startsWith("28")) return new Failure(AUTHENTICATION_FAILED, Reason.LOGIN);
            if (state.equals("42501")) return new Failure(PERMISSION_DENIED, Reason.PRIVILEGE);
            if (state.equals("57014") || state.equals("55P03")) return new Failure(TIMEOUT, Reason.DEADLINE);
            if (state.equals("3D000")) return invalid();
            if (state.equals("55000")) return new Failure(NOT_CONFIGURED, Reason.INSTRUMENTATION);
            if (!state.startsWith("08") && !state.startsWith("53") && !state.startsWith("57"))
                return new Failure(INVALID_RESPONSE, Reason.EXECUTION);
        }
        return new Failure(UNAVAILABLE, Reason.CONNECTION);
    }
}
