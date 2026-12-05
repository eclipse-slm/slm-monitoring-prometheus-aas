package org.eclipse.slm.monitoring.prometheus.aas.api;

import org.eclipse.slm.aas.server.core.endpoint.AasEndpoint;
import org.eclipse.slm.monitoring.prometheus.aas.submodel.FakePrometheus;
import org.eclipse.slm.monitoring.prometheus.aas.submodel.PlatformResourcesSubmodelProvider;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;

import static org.eclipse.slm.monitoring.prometheus.aas.submodel.FakePrometheus.RESOURCE_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The submodel API served by the AAS SDK from the real {@link AasServerConfiguration} and
 * {@link PlatformResourcesSubmodelProvider}; only Prometheus is a fake.
 */
@SpringBootTest(classes = AasServerHttpTest.TestApplication.class, properties = {
        "spring.cloud.consul.enabled=false",
        "spring.cloud.consul.discovery.enabled=false"
})
@AutoConfigureMockMvc
class AasServerHttpTest {

    @Configuration
    @EnableAutoConfiguration
    @Import({AasServerConfiguration.class, PlatformResourcesSubmodelProvider.class})
    static class TestApplication {
    }

    private static final FakePrometheus PROMETHEUS = new FakePrometheus(true);

    @DynamicPropertySource
    static void prometheus(DynamicPropertyRegistry registry) {
        registry.add("prometheus.host", () -> "127.0.0.1");
        registry.add("prometheus.port", PROMETHEUS::port);
    }

    @AfterAll
    static void stopPrometheus() {
        PROMETHEUS.close();
    }

    @Autowired
    private MockMvc mvc;

    @Autowired
    private AasEndpoint endpoint;

    private static String encode(String id) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(id.getBytes(StandardCharsets.UTF_8));
    }

    private static final String SUBMODEL_ID = "PlatformResources-" + RESOURCE_ID;

    @Test
    void getsSubmodelAtItsRegisteredUrl() throws Exception {
        // the URL form the SLM Resource Management puts into the submodel registry
        var url = URI.create(endpoint.submodelUrl(URI.create("http://localhost:9080/monitoring/aas"), Map.of(), SUBMODEL_ID));
        assertEquals("/monitoring/aas/submodels/" + encode(SUBMODEL_ID), url.getPath());

        mvc.perform(get("/submodels/" + encode(SUBMODEL_ID)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(SUBMODEL_ID))
                .andExpect(jsonPath("$.idShort").value("PlatformResources"))
                .andExpect(jsonPath("$.submodelElements[?(@.idShort=='OS')].value").value("Ubuntu 22.04"));
    }

    @Test
    void getsSubmodelElementAndValue() throws Exception {
        var base = "/submodels/" + encode(SUBMODEL_ID);
        mvc.perform(get(base + "/submodel-elements/CPULoad"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.value").value("20.5"));
        mvc.perform(get(base + "/$value"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ProArc").value("x86_64"));
    }

    @Test
    void listsTheMonitoredResources() throws Exception {
        mvc.perform(get("/submodels"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.length()").value(1))
                .andExpect(jsonPath("$.result[0].id").value(SUBMODEL_ID));
    }

    @Test
    void invalidResourceIdIs404() throws Exception {
        mvc.perform(get("/submodels/" + encode("PlatformResources-not-a-uuid")))
                .andExpect(status().isNotFound());
    }

    @Test
    void foreignSubmodelIdIs404() throws Exception {
        mvc.perform(get("/submodels/" + encode("DeviceInfo-" + RESOURCE_ID)))
                .andExpect(status().isNotFound());
    }

    @Test
    void writesAreNotImplemented() throws Exception {
        mvc.perform(delete("/submodels/" + encode(SUBMODEL_ID)))
                .andExpect(status().isNotImplemented());
    }

    @Test
    void describesItself() throws Exception {
        mvc.perform(get("/description"))
                .andExpect(status().isOk());
    }

    @Test
    void servesOpenApiGroupOfTheEndpoint() throws Exception {
        mvc.perform(get("/v3/api-docs/aas"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/submodels/{submodelIdentifier}']").exists());
    }
}
