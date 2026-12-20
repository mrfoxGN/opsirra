package com.opsirra.ai.internal;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import org.eclipse.jetty.client.HttpClient;
import org.eclipse.jetty.client.Request;
import org.eclipse.jetty.io.Transport;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpResponse;

/** Synchronous RestClient only. Each worker owns its request until the bounded body read ends. */
final class UnixClient extends HttpClient {
    private final Transport socket;
    private final ThreadLocal<Request> pending = new ThreadLocal<>();

    UnixClient(Path path, AiConfiguration.Settings settings) {
        socket = new Transport.TCPUnix(path);
        setConnectTimeout(settings.connectMs());
        setMaxConnectionsPerDestination(settings.concurrency());
        setFollowRedirects(false);
    }

    @Override public Request newRequest(URI uri) {
        var request = super.newRequest(uri).transport(socket);
        pending.set(request);
        return request;
    }

    ClientHttpResponse execute(HttpRequest request, byte[] body, ClientHttpRequestExecution chain)
            throws IOException {
        try {
            return chain.execute(request, body);
        } catch (IOException | RuntimeException failure) {
            // Spring can return from the interrupted wait while Jetty still owns the socket.
            var active = pending.get();
            if (active != null) active.abort(failure);
            throw failure;
        } finally {
            pending.remove();
        }
    }
}
