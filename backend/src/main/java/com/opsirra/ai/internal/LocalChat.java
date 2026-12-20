package com.opsirra.ai.internal;

import java.io.*;
import java.net.http.HttpClient;
import java.time.Duration;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.springframework.ai.chat.messages.*;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.ollama.OllamaChatModel;
import org.springframework.ai.ollama.api.*;
import org.springframework.http.*;
import org.springframework.http.client.*;
import org.springframework.retry.support.RetryTemplate;
import org.springframework.web.client.RestClient;

final class LocalChat implements Execution.Chat, AutoCloseable {
    private final AutoCloseable transport;
    private final ChatModel chat;
    private final String model;

    LocalChat(AiConfiguration.Settings settings) {
        this(settings, Path.of("/run/opsirra-ai/ollama.sock"));
    }

    LocalChat(AiConfiguration.Settings settings, Path socket) {
        model = settings.model();
        ClientHttpRequestFactory factory;
        var rest = RestClient.builder();
        if ("unix".equals(settings.transport())) {
            var jetty = new UnixClient(socket, settings);
            var unix = new JettyClientHttpRequestFactory(jetty);
            unix.setReadTimeout(settings.deadlineMs());
            factory = unix;
            transport = jetty::stop;
            rest.requestInterceptor(jetty::execute);
        } else {
            var http = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(settings.connectMs()))
                    .version(HttpClient.Version.HTTP_1_1).build();
            var jdk = new JdkClientHttpRequestFactory(http);
            jdk.setReadTimeout(settings.deadlineMs());
            factory = jdk;
            transport = http::shutdownNow;
        }
        rest.requestFactory(factory).requestInterceptor((request, body, chain) -> {
            try (var response = chain.execute(request, body)) {
                if ("unix".equals(settings.transport())) {
                    switch (response.getStatusCode().value()) {
                        case 429 -> throw new Busy();
                        case 504 -> throw new java.net.http.HttpTimeoutException("Proxy deadline");
                        case 413 -> throw new Oversize();
                    }
                }
                if (!response.getStatusCode().is2xxSuccessful()) throw new IOException("Provider unavailable");
                byte[] bytes = response.getBody().readNBytes(65537);
                if (bytes.length > 65536) throw new Oversize();
                return new Buffered(response.getHeaders(), bytes);
            }
        });
        var api = OllamaApi.builder().baseUrl(settings.url()).restClientBuilder(rest).build();
        chat = OllamaChatModel.builder().ollamaApi(api)
                .defaultOptions(OllamaChatOptions.builder().model(model).build())
                .retryTemplate(RetryTemplate.builder().maxAttempts(1).build())
                .toolExecutionEligibilityPredicate((options, response) -> false).build();
    }

    public String call(String instructions, String evidence, Map<String, Object> schema) {
        var options = OllamaChatOptions.builder().model(model).temperature(0.0).numPredict(256)
                .numCtx(4096).internalToolExecutionEnabled(false).format(schema).build();
        var result = chat.call(new Prompt(List.of(new SystemMessage(instructions),
                new UserMessage(evidence)), options));
        if (!model.equals(result.getMetadata().getModel()) || result.getResult() == null ||
                result.getResult().getOutput().hasToolCalls()) return null;
        return result.getResult().getOutput().getText();
    }

    public void close() throws Exception { transport.close(); }

    static final class Busy extends IOException {}

    static final class Oversize extends IOException {}

    private record Buffered(HttpHeaders headers, byte[] data) implements ClientHttpResponse {
        public HttpHeaders getHeaders() { return headers; }
        public HttpStatusCode getStatusCode() { return HttpStatus.OK; }
        public String getStatusText() { return "OK"; }
        public InputStream getBody() { return new ByteArrayInputStream(data); }
        public void close() {}
    }
}
