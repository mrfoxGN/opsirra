package com.opsirra.monitoring;

import com.opsirra.integration.Observability.*;
import com.opsirra.registry.Mapping;
import com.opsirra.monitoring.Rule.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.opsirra.monitoring.Rule.Outcome.*;

class DetectorTest {
    final Selection selector = new Selection("checkout", "lab", "app", "env");
    final UUID source = UUID.randomUUID();
    final Mapping mapping = new Mapping(UUID.randomUUID(), "shop", "test", source, UUID.randomUUID(),
            selector, selector, Verification.VERIFIED);
    final Config http = new Config(Type.HTTP_5XX_RATE, true, null, 30, null, null, null, null, null);
    final Config availability = new Config(Type.SERVICE_AVAILABILITY, true, null, null, null, null, null, null, null);
    final Instant now = Instant.parse("2026-01-01T00:01:00Z");

    Sample point(String instance, String status, int age, String value) {
        return new Sample(Map.of("instance", instance, "job", "shop", "status", status, "app", "checkout",
                "env", "lab", "__name__", status.isEmpty() ? "up" : "http_server_requests_seconds_count"),
                now.minusSeconds(age), value, source, selector);
    }

    List<Sample> series(String instance, String status, int first, int last) {
        return new ArrayList<>(List.of(point(instance,status,29,""+first), point(instance,status,15,""+first),
                point(instance,status,1,""+last)));
    }

    Reading rate(int errors, int other) {
        var data = series("one","599",100,errors);
        data.addAll(series("two","404",0,other));
        return Detector.classify(http,mapping,now,data);
    }

    @Test void resetsAndHysteresis() {
        assertEquals(VIOLATING, rate(4,16).outcome());
        assertEquals(20, rate(4,16).evidence().requestCount());
        assertEquals(HEALTHY, rate(1,19).outcome());
        assertEquals(NEUTRAL, rate(2,18).outcome());
        assertEquals(UNKNOWN, rate(0,0).outcome());
        assertEquals(UNKNOWN, rate(5,4).outcome());
    }

    @Test void incompleteStatusSeriesCannotProveRecovery() {
        var data = series("one","200",0,100);
        data.addAll(series("one","500",0,1).subList(1,3));
        assertEquals(UNKNOWN,Detector.classify(http,mapping,now,data).outcome());
    }

    @Test void rejectsUnusableData() {
        var rows = series("one","200",0,10);
        for (var bad : List.of(rows.reversed(), rows.subList(1,3), rows.subList(0,2),
                series("one","600",0,12), Collections.<Sample>emptyList()))
            assertEquals(UNKNOWN, Detector.classify(http,mapping,now,bad).outcome());
        for (String value : List.of("NaN","+Inf","-1","0.5")) {
            rows.set(2,point("one","200",1,value));
            assertEquals(UNKNOWN, Detector.classify(http,mapping,now,rows).outcome());
        }
        rows.set(2,new Sample(rows.getFirst().labels(),now,"10",UUID.randomUUID(),selector));
        assertEquals("IDENTITY_MISMATCH", Detector.classify(http,mapping,now,rows).reason());
    }

    @Test void availability() {
        var down = point("one","",1,"0");
        var up = point("two","",1,"1");
        assertEquals(NEUTRAL, Detector.classify(availability,mapping,now,List.of(down,up)).outcome());
        assertEquals(HEALTHY, Detector.classify(availability,mapping,now,List.of(up)).outcome());
        assertEquals(VIOLATING, Detector.classify(availability,mapping,now,List.of(down)).outcome());
        assertEquals(UNKNOWN, Detector.classify(availability,mapping,now,List.of(point("one","",20,"0"))).outcome());
    }

    @Test void consecutiveUsableOnly() {
        var spike = State.paused("PENDING").next(now,rate(4,16),30);
        assertEquals(1,spike.failing());
        assertEquals(2,spike.next(now.plusSeconds(30),rate(4,16),30).failing());
        assertEquals(1,spike.next(now.plusSeconds(61),rate(4,16),30).failing());
        var recovery = spike.next(now.plusSeconds(30),rate(0,20),30);
        assertEquals(0,recovery.failing());
        assertEquals(2,recovery.next(now.plusSeconds(60),rate(0,20),30).healthy());
        assertEquals(0,recovery.next(now.plusSeconds(60),rate(0,0),30).healthy());
        assertEquals(0,spike.next(now.plusSeconds(30),Reading.unknown("STALE"),30).failing());
    }

    @Test void validationAndEligibility() {
        assertThrows(IllegalArgumentException.class, () -> new Config(http.type(),true,null,29,null,null,null,null,null));
        assertThrows(IllegalArgumentException.class, () -> new Config(http.type(),true,null,60,.1,.1,null,null,null));
        var disabled = new Config(http.type(),false,null,null,null,null,null,null,null);
        var unverified = new Mapping(mapping.id(),"shop","test",source,null,selector,null,Verification.UNVERIFIED);
        assertEquals(PAUSED,new Detector(null).read(disabled,mapping,now).outcome());
        assertEquals(PAUSED,new Detector(null).read(http,unverified,now).outcome());
    }

    @Test void alignedLateSuffixCannotEstablishAFullWindowRate() {
        var data = new ArrayList<Sample>();
        for (int i = 0; i < 24; i++) {
            data.add(point("one","200",120-5*i,""+i));
            if (i >= 9) data.add(point("one","500",120-5*i,"100"));
        }
        var config = new Config(http.type(),true,null,120,null,null,null,null,null);
        var reading = Detector.classify(config,mapping,now,data);
        assertEquals(UNKNOWN,reading.outcome());
        assertEquals("PARTIAL_COVERAGE",reading.reason());
        assertNull(reading.evidence());
        data.removeIf(p -> p.labels().get("status").equals("200"));
        assertEquals("SPARSE",Detector.classify(config,mapping,now,data).reason());
    }
}
