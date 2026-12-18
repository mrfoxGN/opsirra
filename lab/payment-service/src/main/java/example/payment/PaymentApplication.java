package example.payment;

import org.slf4j.*;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@SpringBootApplication
@RestController
public class PaymentApplication {
    private static final Logger log = LoggerFactory.getLogger(PaymentApplication.class);
    private final JdbcTemplate database;

    public PaymentApplication(JdbcTemplate database) {
        this.database = database;
    }

    public static void main(String[] args) {
        SpringApplication.run(PaymentApplication.class, args);
    }

    public enum Scenario { NORMAL, ERROR, SLOW }

    @PostMapping("/payments")
    ResponseEntity<String> pay(@RequestParam(defaultValue = "NORMAL") Scenario scenario)
            throws InterruptedException {
        long receipt = database.queryForObject("select nextval('receipt')", Long.class);
        if (scenario == Scenario.ERROR) {
            log.error("Simulated payment failure receipt={}", receipt);
            return ResponseEntity.internalServerError().body("Simulated failure");
        }
        if (scenario == Scenario.SLOW) Thread.sleep(750);
        log.info("Payment approved receipt={} scenario={}", receipt, scenario);
        return ResponseEntity.ok("Simulated receipt " + receipt);
    }
}
