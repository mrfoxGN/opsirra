package com.opsirra.ai.internal;

import java.io.*;
import java.net.http.HttpClient;
import java.time.Duration;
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
    private final HttpClient http;
    private final ChatModel chat;
    private final String model;

    LocalChat(AiConfiguration.Settings settings) {
        model = settings.model();
        http = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(settings.connectMs()))
                .version(HttpClient.Version.HTTP_1_1).build();
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(settings.deadlineMs());
        var rest = RestClient.builder().requestFactory(factory).requestInterceptor((request, body, chain) -> {
            try (var response = chain.execute(request, body)) {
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

    public void close() { http.shutdownNow(); }

    static final class Oversize extends IOException {}

    private record Buffered(HttpHeaders headers, byte[] data) implements ClientHttpResponse {
        public HttpHeaders getHeaders() { return headers; }
        public HttpStatusCode getStatusCode() { return HttpStatus.OK; }
        public String getStatusText() { return "OK"; }
        public InputStream getBody() { return new ByteArrayInputStream(data); }
        public void close() {}
    }
}
