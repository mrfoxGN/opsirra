package com.opsirra.monitoring;

import java.util.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
record RuleApi(Rules rules) {
    @GetMapping("/services/{service}/monitoring/rules")
    List<Rule> list(@PathVariable UUID service) { return rules.list(service); }

    @PostMapping("/services/{service}/monitoring/rules")
    Rule create(@PathVariable UUID service, @RequestBody Rule.Config config) {
        return rules.create(service, config);
    }

    @GetMapping("/monitoring/rules/{id}")
    Rule get(@PathVariable UUID id) { return rules.get(id, false); }

    @PutMapping("/monitoring/rules/{id}")
    Rule change(@PathVariable UUID id, @RequestBody Rule.Config config) { return rules.change(id, config); }

    @GetMapping("/monitoring/rules/{id}/state")
    Rule.State state(@PathVariable UUID id) { return get(id).state(); }
}
