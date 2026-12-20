package com.opsirra.database.internal.postgresql;

import java.io.IOException;
import java.net.*;
import java.sql.*;
import java.util.Properties;
import javax.net.SocketFactory;
import com.opsirra.database.internal.Budget;

/** pgJDBC creates this factory by name. The worker owns exactly one cancellable physical socket. */
public final class DiagnosticSockets extends SocketFactory {
    private static final ThreadLocal<Socket> CURRENT = new ThreadLocal<>();

    static Connection open(PostgresProfiles.Profile profile, Properties settings, Budget budget)
            throws SQLException, IOException {
        var socket = new Socket(Proxy.NO_PROXY);
        try {
            budget.onAbort(() -> {
                try { socket.close(); } catch (IOException ignored) { }
            });
            socket.connect(new InetSocketAddress(profile.address(), profile.port()), 3000);
            CURRENT.set(socket);
            settings.setProperty("socketFactory", DiagnosticSockets.class.getName());
            // The deadline closes the underlying socket even during authentication. Keep
            // pgJDBC synchronous so a login timer cannot leave a detached connector thread.
            settings.setProperty("loginTimeout", "0");
            return DriverManager.getConnection("jdbc:postgresql://" + profile.address() + ":" +
                    profile.port() + "/" + profile.database(), settings);
        } catch (SQLException | IOException | RuntimeException failure) {
            socket.close();
            throw failure;
        } finally {
            CURRENT.remove();
        }
    }

    @Override public Socket createSocket() throws IOException {
        var socket = CURRENT.get();
        CURRENT.remove();
        if (socket == null) throw new IOException("No approved socket");
        return socket;
    }

    @Override public Socket createSocket(String h, int p) throws IOException { throw new IOException(); }
    @Override public Socket createSocket(InetAddress h, int p) throws IOException { throw new IOException(); }
    @Override public Socket createSocket(String h, int p, InetAddress l, int lp) throws IOException { throw new IOException(); }
    @Override public Socket createSocket(InetAddress h, int p, InetAddress l, int lp) throws IOException { throw new IOException(); }
}
