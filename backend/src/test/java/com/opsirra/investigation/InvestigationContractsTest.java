package com.opsirra.investigation;

import com.opsirra.investigation.Execution.*;
import com.opsirra.investigation.InvestigationAgent.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class InvestigationContractsTest {
    final Instant now = Instant.parse("2026-12-20T12:00:00Z");
    final Investigation context = new Investigation(new Investigation.Id(UUID.randomUUID()),
            UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "lab", now.minusSeconds(60),
            now, now.plusSeconds(30));
    final Capability capability = new Capability("fixture.observe");
    final Metadata collector = new Metadata(new Id("fixture"), "1.0", Role.COLLECTOR, Set.of(capability));
    final Attempt first = new Attempt(UUID.randomUUID(), context.id(), collector, capability);
    final Budget budget = new Budget(now.plusSeconds(10), 2);
    final Request request = new Request(context, first, budget, Map.of());
    final Evidence sample = observation(first);

    Evidence observation(Attempt producer) {
        var provenance = new Evidence.Provenance(producer, UUID.randomUUID(), "sample", now, now.plusSeconds(1));
        return new Evidence(UUID.randomUUID(), provenance, "count", new Evidence.Measurement(BigDecimal.ONE, "items"));
    }

    @Test void extensibleMetadataIsImmutable() {
        var capabilities = new HashSet<>(Set.of(new Capability("future.check")));
        var metadata = new Metadata(new Id("future"), "v2", Role.COLLECTOR, capabilities);
        capabilities.clear();
        assertEquals(1,metadata.capabilities().size());
        assertThrows(UnsupportedOperationException.class,metadata.capabilities()::clear);
        assertThrows(IllegalArgumentException.class, () -> new Id("bad id"));
        assertThrows(IllegalArgumentException.class, () -> new Capability(""));
        assertThrows(IllegalArgumentException.class, () -> new Metadata(collector.id(),"1",Role.COLLECTOR,Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new Attempt(UUID.randomUUID(),context.id(),metadata,capability));
    }

    @Test void contextAndBudgetAreNested() {
        assertThrows(IllegalArgumentException.class, () -> new Investigation(context.id(),context.correlationId(),
                context.incidentId(),context.serviceId(),"lab",now,now,context.deadline()));
        assertThrows(IllegalArgumentException.class, () -> new Budget(now,0));
        assertThrows(IllegalArgumentException.class, () -> new Request(context,first,
                new Budget(context.deadline().plusSeconds(1),1),Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new Request(context,first,budget,Map.of(sample.id(),sample)));
    }

    @Test void parallelAttemptsCannotClaimSiblingObservations() {
        var sibling = new Attempt(UUID.randomUUID(),context.id(),collector,capability);
        var other = new Request(context,sibling,budget,Map.of());
        assertThrows(IllegalArgumentException.class, () -> success(other,sample));
        assertThrows(IllegalArgumentException.class, () -> success(request,sample,sample));
        assertThrows(IllegalArgumentException.class, () -> success(request,sample,observation(first),observation(first)));
        assertThrows(IllegalArgumentException.class, () -> new Evidence.Provenance(first,UUID.randomUUID(),
                "operation",now,now.minusSeconds(1)));
        assertEquals(first,success(request,sample).request().attempt());
    }

    @Test void reasoningIsConfinedToSuppliedEvidence() {
        var metadata = new Metadata(new Id("analysis"),"1",Role.REASONER,Set.of(capability));
        var attempt = new Attempt(UUID.randomUUID(),context.id(),metadata,capability);
        var inputs = new HashMap<>(Map.of(sample.id(),sample));
        var reasoning = new Request(context,attempt,budget,inputs);
        inputs.clear();
        assertThrows(IllegalArgumentException.class, () -> new Request(context,attempt,budget,inputs));
        assertThrows(IllegalArgumentException.class, () -> observation(attempt));
        var citations = new HashSet<>(Set.of(sample.id()));
        var conclusion = new Conclusion("One item observed",citations);
        citations.clear();
        assertEquals(Status.SUCCESS,success(reasoning,conclusion).status());
        assertThrows(IllegalArgumentException.class, () -> success(request,conclusion));
        assertThrows(IllegalArgumentException.class, () -> success(reasoning,new Conclusion("Unlinked",Set.of(UUID.randomUUID()))));
        var foreign = observation(new Attempt(UUID.randomUUID(),new Investigation.Id(UUID.randomUUID()),collector,capability));
        assertThrows(IllegalArgumentException.class, () -> new Request(context,attempt,budget,Map.of(foreign.id(),foreign)));
    }

    @Test void partialResultsRetainOnlyCompletedOutputs() {
        var outputs = new ArrayList<Output>(List.of(sample));
        var result = new Result(request,Status.PARTIAL,Failure.DEADLINE,Duration.ofSeconds(10),outputs);
        outputs.clear();
        assertEquals(List.of(sample),result.outputs());
        assertThrows(UnsupportedOperationException.class,result.outputs()::clear);
        assertThrows(IllegalArgumentException.class, () -> new Result(request,Status.PARTIAL,Failure.LIMIT,Duration.ZERO,List.of()));
        assertThrows(IllegalArgumentException.class, () -> new Result(request,Status.FAILED,Failure.BUSY,Duration.ZERO,List.of(sample)));
    }

    @Test void terminalFailuresHaveExplicitReasons() {
        assertEquals(Failure.CANCELLED,new Result(request,Status.CANCELLED,Failure.CANCELLED,Duration.ZERO,List.of()).failure());
        assertEquals(Failure.DEADLINE,new Result(request,Status.TIMEOUT,Failure.DEADLINE,Duration.ZERO,List.of()).failure());
        assertThrows(IllegalArgumentException.class, () -> new Result(request,Status.TIMEOUT,Failure.NONE,Duration.ZERO,List.of()));
        assertThrows(IllegalArgumentException.class, () -> new Result(request,Status.SUCCESS,Failure.UNAVAILABLE,Duration.ZERO,List.of()));
        assertThrows(IllegalArgumentException.class, () -> new Result(request,Status.FAILED,Failure.BUSY,Duration.ofSeconds(-1),List.of()));
    }

    Result success(Request req, Output... outputs) {
        return new Result(req,Status.SUCCESS,Failure.NONE,Duration.ZERO,List.of(outputs));
    }
}
