package com.opsirra.monitoring;

import com.opsirra.integration.Observability;
import com.opsirra.integration.Observability.*;
import com.opsirra.monitoring.Rule.*;
import com.opsirra.registry.Mapping;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;

class EvaluatorTest {
    @Test void failureIsSanitizedAndNextServiceRunsAtUtcClockTime() {
        var rules = mock(Rules.class);
        var hub = mock(Observability.class);
        var at = Instant.parse("2026-12-18T10:00:00Z");
        var clock = Clock.fixed(at, ZoneOffset.UTC);
        var config = new Config(Type.SERVICE_AVAILABILITY,true,null,null,null,null,null,null,null);
        var first = new Rule(UUID.randomUUID(),UUID.randomUUID(),config,1,State.paused("PENDING"));
        var next = new Rule(UUID.randomUUID(),UUID.randomUUID(),config,1,State.paused("PENDING"));
        when(rules.due(at.minusSeconds(30))).thenReturn(List.of(first,next));
        var source = UUID.randomUUID();
        var a = new Selection("a","lab");
        var b = new Selection("b","lab");
        var one = new Mapping(first.serviceId(),"a","lab",source,null,a,a,Verification.VERIFIED);
        var two = new Mapping(next.serviceId(),"b","lab",source,null,b,b,Verification.VERIFIED);
        when(rules.mapping(first.serviceId())).thenReturn(one);
        when(rules.mapping(next.serviceId())).thenReturn(two);
        when(hub.raw(source,a,Signal.UP,30,at)).thenThrow(new RuntimeException("sensitive detail"));
        when(hub.raw(source,b,Signal.UP,30,at)).thenReturn(List.of(new Sample(Map.of("__name__","up",
                "job","test","instance","two","service","b","environment","lab"),at,"1",source,b)));
        var detector = new Detector(hub);
        new Evaluator(rules,detector,clock,30).tick();
        verify(rules).apply(first,one,at,Reading.unknown("PROVIDER_FAILURE"),30);
        verify(rules).apply(eq(next),eq(two),eq(at),argThat(r -> r.outcome() == Outcome.HEALTHY),eq(30));
        assertThrows(IllegalArgumentException.class, () -> new Evaluator(rules,detector,clock,0));
    }
}
