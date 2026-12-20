package com.opsirra.database.internal.mysql;

import com.mysql.cj.conf.PropertySet;
import com.mysql.cj.protocol.StandardSocketFactory;
import com.opsirra.database.internal.Budget;
import java.io.IOException;
import java.net.*;
import java.sql.*;
import java.util.Properties;

/** Keep Connector/J's verified TLS handshake while making its underlying socket cancellable. */
public final class MySqlSockets extends StandardSocketFactory {
    private static final ThreadLocal<Socket> CURRENT = new ThreadLocal<>();

    static Connection open(MySqlProfiles.Profile profile, Properties properties, Budget budget)
            throws IOException, SQLException {
        var socket = new Socket(Proxy.NO_PROXY);
        try {
            budget.onAbort(() -> {
                try { socket.close(); } catch (IOException ignored) { }
            });
            CURRENT.set(socket);
            properties.setProperty("socketFactory", MySqlSockets.class.getName());
            return DriverManager.getConnection("jdbc:mysql://" + profile.address() + ":" + profile.port() + "/", properties);
        } catch (RuntimeException | SQLException e) {
            socket.close();
            throw e;
        } finally {
            CURRENT.remove();
            properties.clear();
        }
    }

    @Override protected Socket createSocket(PropertySet ignored) {
        var socket = CURRENT.get();
        CURRENT.remove();
        if (socket == null) throw new IllegalStateException("No approved socket");
        return socket;
    }
}
