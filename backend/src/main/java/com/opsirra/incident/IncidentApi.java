package com.opsirra.incident;

import com.opsirra.incident.Incidents.*;
import java.util.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/incidents")
record IncidentApi(Incidents incidents) {
    @GetMapping List<Incident> list(@RequestParam(required=false) Status status,
            @RequestParam(required=false) UUID serviceId, @RequestParam(required=false) Severity severity,
            @RequestParam(defaultValue="25") int limit, @RequestParam(defaultValue="0") int offset) {
        return incidents.list(status, serviceId, severity, limit, offset);
    }
    @GetMapping("/{id}") Incident get(@PathVariable UUID id) { return incidents.get(id); }
    @GetMapping("/{id}/history") List<Transition> history(@PathVariable UUID id) { return incidents.history(id); }
}
