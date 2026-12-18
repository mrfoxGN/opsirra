package com.opsirra.integration.infrastructure;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.opsirra.integration.Observability.Selection;
import com.opsirra.integration.domain.Source;
import com.opsirra.integration.infrastructure.prometheus.Prometheus;
import com.opsirra.integration.ports.UpstreamFailure;
import org.junit.jupiter.api.Test;
import org.springframework.http.*;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class ExternalApiTest {
    @Test void encodesSelectorAndRejectsRedirect() {
        var builder = RestClient.builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        var adapter = new Prometheus(new ExternalApi("PROMETHEUS=http://metrics",
                new ObjectMapper(), builder.build()));
        var source = new Source("shop", Source.Type.PROMETHEUS, "http://metrics", null);
        server.expect(requestTo("http://metrics/api/v1/query?query=up%7Bservice%3D%22pay%22%2Cenvironment%3D%22lab%22%7D"))
                .andRespond(withSuccess("""
                        {"status":"success","data":{"resultType":"vector","result":[]}}
                        """, MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://metrics/api/v1/label/job/values"))
                .andRespond(withStatus(HttpStatus.FOUND).header("Location", "http://other"));
        assertTrue(adapter.query(source, new Selection("pay", "lab"), "up", null, null).isEmpty());
        assertThrows(UpstreamFailure.class, () -> adapter.labels(source));
        server.verify();
    }
}
