package example.order;

import java.net.http.HttpClient;
import java.time.Duration;
import org.slf4j.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.*;

@SpringBootApplication
@RestController
public class OrderApplication {
    private static final Logger log = LoggerFactory.getLogger(OrderApplication.class);
    private final RestClient payments;

    public OrderApplication(@Value("${payment.url}") String url) {
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2)).build());
        factory.setReadTimeout(Duration.ofSeconds(4));
        payments = RestClient.builder().baseUrl(url).requestFactory(factory).build();
    }

    public static void main(String[] args) {
        SpringApplication.run(OrderApplication.class, args);
    }

    public enum Scenario { NORMAL, ERROR, SLOW }

    @PostMapping("/orders")
    ResponseEntity<String> order(@RequestParam(defaultValue = "NORMAL") Scenario scenario) {
        try {
            String receipt = payments.post().uri("/payments?scenario={mode}", scenario)
                    .retrieve().body(String.class);
            log.info("Order accepted scenario={}", scenario);
            return ResponseEntity.ok(receipt);
        } catch (HttpServerErrorException ex) {
            log.error("Payment failed scenario={}", scenario);
            return ResponseEntity.internalServerError().body("Order failed");
        } catch (RestClientException ex) {
            log.warn("Payment unavailable");
            return ResponseEntity.status(503).body("Payment unavailable");
        }
    }
}
