package org.eclipse.slm.monitoring.prometheus.aas.api;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import org.eclipse.slm.monitoring.prometheus.aas.submodel.FakePrometheus;
import org.eclipse.slm.monitoring.prometheus.aas.submodel.PlatformResourcesSubmodelProvider;
import org.eclipse.slm.common.accesscheck.ResourceAccessClient;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Date;
import java.util.List;

import static org.eclipse.slm.monitoring.prometheus.aas.submodel.FakePrometheus.RESOURCE_ID;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Real signed tokens against the decoder of {@code common.access-check} with
 * {@code slm.access-check.audiences=prometheus-aas}: a token without that audience is rejected.
 */
@SpringBootTest(classes = AudienceCheckHttpTest.TestApplication.class, properties = {
        "spring.cloud.consul.enabled=false",
        "spring.cloud.consul.discovery.enabled=false",
        "slm.access-check.issuer=http://keycloak.test/realms/fabos",
        "slm.access-check.audiences=prometheus-aas"
})
@AutoConfigureMockMvc
class AudienceCheckHttpTest {

    @Configuration
    @EnableAutoConfiguration
    @Import({AasServerConfiguration.class, SecurityConfiguration.class, PlatformResourcesSubmodelProvider.class})
    static class TestApplication {
    }

    private static final String ISSUER = "http://keycloak.test/realms/fabos";
    private static final FakePrometheus PROMETHEUS = new FakePrometheus(true);
    private static final RSAKey KEY;
    private static final HttpServer JWKS;

    static {
        try {
            KEY = new RSAKeyGenerator(2048).keyID("test").generate();
            JWKS = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            var body = new JWKSet(KEY.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
            JWKS.createContext("/certs", exchange -> {
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            JWKS.start();
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("prometheus.host", () -> "127.0.0.1");
        registry.add("prometheus.port", PROMETHEUS::port);
        registry.add("slm.access-check.jwk-set-uri", () -> "http://127.0.0.1:" + JWKS.getAddress().getPort() + "/certs");
    }

    @AfterAll
    static void stop() {
        PROMETHEUS.close();
        JWKS.stop(0);
    }

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private ResourceAccessClient resourceAccess;

    private static String token(List<String> audience) throws Exception {
        var claims = new JWTClaimsSet.Builder().issuer(ISSUER).subject("user").audience(audience)
                .expirationTime(new Date(System.currentTimeMillis() + 60_000)).build();
        var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("test").build(), claims);
        jwt.sign(new RSASSASigner(KEY));
        return jwt.serialize();
    }

    private static String submodelPath() {
        var id = "PlatformResources-" + RESOURCE_ID;
        return "/submodels/" + Base64.getUrlEncoder().withoutPadding().encodeToString(id.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void acceptsATokenWithTheOwnAudience() throws Exception {
        when(resourceAccess.mayRead(any(), any())).thenReturn(true);
        when(resourceAccess.filterReadable(any(), anyCollection(), any())).thenAnswer(i -> i.getArgument(1));
        mvc.perform(get(submodelPath()).header("Authorization", "Bearer " + token(List.of("ui", "prometheus-aas"))))
                .andExpect(status().isOk());
    }

    @Test
    void rejectsATokenWithoutTheOwnAudience() throws Exception {
        mvc.perform(get(submodelPath()).header("Authorization", "Bearer " + token(List.of("resource_management", "basyx"))))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void rejectsATokenWithoutAudience() throws Exception {
        mvc.perform(get("/submodels").header("Authorization", "Bearer " + token(List.of())))
                .andExpect(status().isUnauthorized());
    }
}
