package com.opsirra.integration.infrastructure;

import com.fasterxml.jackson.databind.*;
import com.opsirra.integration.domain.Source;
import com.opsirra.integration.ports.*;
import java.net.*;
import java.net.http.HttpTimeoutException;
import java.io.IOException;
import static com.opsirra.integration.ports.UpstreamFailure.Reason.*;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

@Component
public class ExternalApi implements Destinations {
    private final List<String> approved;
    private final RestClient client;
    private final ObjectMapper mapper;

    @org.springframework.beans.factory.annotation.Autowired
    public ExternalApi(@Value("${opsirra.destinations}") String destinations, ObjectMapper mapper) {
        this(destinations, mapper, httpClient());
    }

    ExternalApi(String destinations, ObjectMapper mapper, RestClient client) {
        this.client = client;
        approved = Arrays.asList(destinations.split(","));
        this.mapper = mapper;
    }

    private static RestClient httpClient() {
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(3)).build());
        factory.setReadTimeout(Duration.ofSeconds(8));
        return RestClient.builder().requestFactory(factory).build();
    }

    @Override
    public void validate(Source source) {
        URI uri = URI.create(source.getEndpoint());
        String ref = source.getAuthenticationReference();
        String key = source.getIntegrationType() + "=" + uri + (ref == null ? "" : "|" + ref);
        if (!approved.contains(key) || uri.getHost() == null || uri.getUserInfo() != null
                || uri.getPort() == 0 || uri.getPort() > 65535 || uri.getRawAuthority().endsWith(":")
                || uri.getQuery() != null || uri.getFragment() != null
                || !uri.getRawPath().matches("(/[a-zA-Z0-9_-]+)*")
                || !Set.of("http", "https").contains(uri.getScheme())
                || (ref != null && (!"https".equals(uri.getScheme()) || !ref.matches("[A-Z0-9_]{1,64}"))))
            throw new IllegalArgumentException("Destination denied");
    }

    public JsonNode get(Source source, String path, Map<String,String> params) {
        try {
            try {
                validate(source);
            } catch (IllegalArgumentException rejected) {
                throw new UpstreamFailure(DESTINATION_DENIED);
            }
            var url = UriComponentsBuilder.fromUriString(source.getEndpoint()).path(path);
            params.forEach((key, value) -> url.queryParam(key, "{" + key + "}"));
            var request = client.get().uri(url.encode().buildAndExpand(params).toUri());
            if (source.getAuthenticationReference() != null) {
                String token = System.getenv("OPSIRRA_TOKEN_" + source.getAuthenticationReference());
                if (token == null || !token.matches("[a-zA-Z0-9._~+/-]+=*"))
                    throw new UpstreamFailure(AUTHENTICATION_FAILURE);
                request.headers(headers -> headers.setBearerAuth(token));
            }
            return request.exchange((req, res) -> {
                int status = res.getStatusCode().value();
                if (status == 401 || status == 403) throw new UpstreamFailure(AUTHENTICATION_FAILURE);
                if (status == 408 || status == 504) throw new UpstreamFailure(REQUEST_TIMEOUT);
                if (status == 400 || status == 422) throw new UpstreamFailure(INVALID_QUERY);
                if (status == 429 || status >= 500) throw new UpstreamFailure(PROVIDER_UNAVAILABLE);
                require(res.getStatusCode().is2xxSuccessful());
                byte[] bytes = res.getBody().readNBytes(4_194_305);
                require(bytes.length <= 4_194_304);
                JsonNode root = mapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                        .readTree(bytes);
                require("success".equals(root.path("status").asText()) && root.hasNonNull("data"));
                return root.get("data");
            });
        } catch (UpstreamFailure known) {
            throw known;
        } catch (RuntimeException failure) {
            for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
                if (cause instanceof com.fasterxml.jackson.core.JacksonException) throw new UpstreamFailure();
                if (cause instanceof HttpTimeoutException || cause instanceof SocketTimeoutException
                        || cause instanceof java.util.concurrent.TimeoutException)
                    throw new UpstreamFailure(REQUEST_TIMEOUT);
                if (cause instanceof IOException) throw new UpstreamFailure(CONNECTION_FAILURE);
            }
            throw new UpstreamFailure();
        }
    }

    public List<String> labels(Source source, String path) {
        JsonNode data = get(source, path, Map.of());
        require(data.isArray());
        List<String> labels = new ArrayList<>();
        data.forEach(label -> labels.add(text(label)));
        return labels;
    }

    public static String text(JsonNode node) {
        require(node.isTextual());
        return node.textValue();
    }

    public static void require(boolean condition) {
        if (!condition) throw new UpstreamFailure();
    }
}
