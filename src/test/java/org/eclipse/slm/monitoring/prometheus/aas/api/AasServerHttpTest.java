package org.eclipse.slm.monitoring.prometheus.aas.api;

import org.eclipse.slm.aas.server.core.endpoint.AasEndpoint;
import org.eclipse.slm.monitoring.prometheus.aas.submodel.FakePrometheus;
import org.eclipse.slm.monitoring.prometheus.aas.submodel.PlatformResourcesSubmodelProvider;
import org.junit.jupiter.api.AfterAll;
import org.eclipse.slm.common.accesscheck.ResourceAccessClient;
import org.eclipse.slm.monitoring.prometheus.aas.submodel.PlatformResourcesSubmodelProviderTestAccess;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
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
        "spring.cloud.consul.discovery.enabled=false",
        // a decoder is needed for the context; the tests authenticate with jwt() and never decode
        "slm.access-check.jwk-set-uri=http://127.0.0.1:1/certs"
})
@AutoConfigureMockMvc
class AasServerHttpTest {

    @Configuration
    @EnableAutoConfiguration
    @Import({AasServerConfiguration.class, SecurityConfiguration.class, PlatformResourcesSubmodelProvider.class})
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

    @MockitoBean
    private ResourceAccessClient resourceAccess;

    @BeforeEach
    void allowTheCaller() {
        var allowAll = PlatformResourcesSubmodelProviderTestAccess.allowOnly("caller-token");
        when(resourceAccess.mayRead(any(), any())).thenAnswer(i -> allowAll.mayRead(i.getArgument(0), i.getArgument(1)));
        when(resourceAccess.filterReadable(any(), anyCollection(), any())).thenAnswer(
                i -> allowAll.filterReadable(i.getArgument(0), i.getArgument(1), i.getArgument(2)));
    }

    private static RequestPostProcessor caller() {
        return jwt().jwt(token -> token.tokenValue("caller-token"));
    }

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

        mvc.perform(get("/submodels/" + encode(SUBMODEL_ID)).with(caller()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(SUBMODEL_ID))
                .andExpect(jsonPath("$.idShort").value("PlatformResources"))
                .andExpect(jsonPath("$.submodelElements[?(@.idShort=='OS')].value").value("Ubuntu 22.04"));
    }

    @Test
    void getsSubmodelElementAndValue() throws Exception {
        var base = "/submodels/" + encode(SUBMODEL_ID);
        mvc.perform(get(base + "/submodel-elements/CPULoad").with(caller()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.value").value("20.5"));
        mvc.perform(get(base + "/$value").with(caller()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ProArc").value("x86_64"));
    }

    @Test
    void listsTheMonitoredResources() throws Exception {
        mvc.perform(get("/submodels").with(caller()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.length()").value(1))
                .andExpect(jsonPath("$.result[0].id").value(SUBMODEL_ID));
    }

    @Test
    void needsAToken() throws Exception {
        mvc.perform(get("/submodels/" + encode(SUBMODEL_ID)))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/submodels"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void anotherCallerGets404AndAnEmptyList() throws Exception {
        var other = jwt().jwt(token -> token.tokenValue("other-token"));
        mvc.perform(get("/submodels/" + encode(SUBMODEL_ID)).with(other))
                .andExpect(status().isNotFound());
        mvc.perform(get("/submodels").with(other))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.length()").value(0));
    }

    @Test
    void invalidResourceIdIs404() throws Exception {
        mvc.perform(get("/submodels/" + encode("PlatformResources-not-a-uuid")).with(caller()))
                .andExpect(status().isNotFound());
    }

    @Test
    void foreignSubmodelIdIs404() throws Exception {
        mvc.perform(get("/submodels/" + encode("DeviceInfo-" + RESOURCE_ID)).with(caller()))
                .andExpect(status().isNotFound());
    }

    @Test
    void writesAreNotImplemented() throws Exception {
        mvc.perform(delete("/submodels/" + encode(SUBMODEL_ID)).with(caller()))
                .andExpect(status().isNotImplemented());
    }

    @Test
    void describesItself() throws Exception {
        mvc.perform(get("/description").with(caller()))
                .andExpect(status().isOk());
    }

    @Test
    void servesOpenApiGroupOfTheEndpoint() throws Exception {
        mvc.perform(get("/v3/api-docs/aas").with(caller()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/submodels/{submodelIdentifier}']").exists());
    }
}
