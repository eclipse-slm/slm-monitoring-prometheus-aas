package org.eclipse.slm.monitoring.prometheus.aas.discovery;

import org.eclipse.digitaltwin.aas4j.v3.model.Submodel;
import org.eclipse.digitaltwin.aas4j.v3.model.SubmodelDescriptor;
import org.eclipse.digitaltwin.aas4j.v3.model.impl.DefaultEndpoint;
import org.eclipse.digitaltwin.aas4j.v3.model.impl.DefaultProtocolInformation;
import org.eclipse.digitaltwin.aas4j.v3.model.impl.DefaultSubmodelDescriptor;
import org.eclipse.slm.aas.clients.events.SubmodelEvent;
import org.eclipse.slm.aas.clients.shellrepository.AasRepositoryClient;
import org.eclipse.slm.aas.clients.shellservice.AasServiceClient;
import org.eclipse.slm.aas.clients.submodelregistry.SubmodelRegistryClient;
import org.eclipse.slm.aas.core.events.SubmodelRepositoryTopics.Type;
import org.eclipse.slm.aas.submodeltemplates.aid.AidInterfaceSpec;
import org.eclipse.slm.aas.submodeltemplates.aid.AidProtocol;
import org.eclipse.slm.aas.submodeltemplates.aid.AidSecurityScheme;
import org.eclipse.slm.aas.submodeltemplates.aid.AidSubmodelBuilder;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DiscoveryTest {

    private static final String PROM = AidTargets.PURPOSE_PROMETHEUS_METRICS;

    static Submodel aid(String resourceId, AidInterfaceSpec... specs) {
        return AidSubmodelBuilder.build(AidTargets.ID_PREFIX + resourceId, List.of(specs));
    }

    static AidInterfaceSpec spec(String idShort, String host, int port, List<String> purposes, AidSecurityScheme security) {
        return spec(idShort, host, port, purposes, security, "capability:node-exporter");
    }

    static AidInterfaceSpec spec(String idShort, String host, int port, List<String> purposes, AidSecurityScheme security,
                                 String source) {
        var qualifiers = source == null ? List.<org.eclipse.digitaltwin.aas4j.v3.model.Qualifier>of()
                : List.<org.eclipse.digitaltwin.aas4j.v3.model.Qualifier>of(new org.eclipse.digitaltwin.aas4j.v3.model.impl.DefaultQualifier.Builder()
                .type(AidTargets.SOURCE_QUALIFIER_TYPE)
                .valueType(org.eclipse.digitaltwin.aas4j.v3.model.DataTypeDefXsd.STRING).value(source).build());
        return new AidInterfaceSpec(idShort, "node_exporter", AidProtocol.HTTP, host, port, "/metrics", "text/plain",
                purposes, security, qualifiers, List.of());
    }

    static SubmodelDescriptor descriptor(String id, String href) {
        return new DefaultSubmodelDescriptor.Builder().id(id)
                .endpoints(new DefaultEndpoint.Builder()._interface("SUBMODEL-3.0")
                        .protocolInformation(new DefaultProtocolInformation.Builder().href(href).build()).build())
                .build();
    }

    @Test
    void onlyNosecHttpMetricsInterfacesBecomeTargets() {
        var resource = UUID.randomUUID().toString();
        var targets = AidTargets.of(aid(resource,
                spec("node_exporter__metrics", "fd00::5", 9100, List.of(PROM), AidSecurityScheme.NOSEC),
                spec("node_exporter__secured", "10.0.0.5", 9101, List.of(PROM), AidSecurityScheme.BEARER),
                spec("app__ui", "10.0.0.5", 8080, List.of("https://eclipse.dev/slm/aas/purposes/web-ui"), AidSecurityScheme.NOSEC)));

        assertThat(targets).containsExactly(new ScrapeTarget(resource, "http", "[fd00::5]:9100", "/metrics", "node_exporter"));
        assertThat(AidTargets.of(aid("not-a-uuid", spec("a__b", "h", 1, List.of(PROM), AidSecurityScheme.NOSEC)))).isEmpty();
    }

    @Test
    void onlyInterfacesThatACapabilityReportedBecomeTargets() {
        var resource = UUID.randomUUID().toString();
        var targets = AidTargets.of(aid(resource,
                spec("a__metrics", "10.0.0.5", 9100, List.of(PROM), AidSecurityScheme.NOSEC, "capability:node-exporter"),
                spec("device__m", "10.9.9.9", 9100, List.of(PROM), AidSecurityScheme.NOSEC, "resource-api"),
                spec("b__metrics", "10.9.9.8", 9100, List.of(PROM), AidSecurityScheme.NOSEC, null)));

        assertThat(targets).extracting(ScrapeTarget::hostPort).containsExactly("10.0.0.5:9100");
    }

    @Test
    void theTokenGoesOnlyToTrustedEndpointsWhichMayBeRewritten() {
        var fetcher = new SubmodelFetcher(List.of(
                "https://slm.example:443/resource-management=http://resource-management:9010/resource-management/"),
                () -> Optional.of("t"));

        assertThat(fetcher.resolve("https://slm.example:443/resource-management/resources/submodels/QUlE"))
                .isEqualTo(new SubmodelFetcher.Resolved("http://resource-management:9010/resource-management/resources/submodels/QUlE", true));
        assertThat(fetcher.resolve("https://slm.example:443/resource-management-evil/x").trusted()).isFalse();
        assertThat(fetcher.resolve("http://attacker:80/submodels/x"))
                .isEqualTo(new SubmodelFetcher.Resolved("http://attacker:80/submodels/x", false));
    }

    @Test
    void submodelsOfUntrustedEndpointsAreNotReadByDefault() throws Exception {
        var json = new org.eclipse.digitaltwin.aas4j.v3.dataformat.json.JsonSerializer()
                .write(aid("11111111-1111-1111-1111-111111111111",
                        spec("node_exporter", "10.0.0.1", 9100, List.of(PROM), AidSecurityScheme.NOSEC)));
        var requests = new java.util.concurrent.atomic.AtomicInteger();
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            var body = json.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            var href = "http://127.0.0.1:" + server.getAddress().getPort() + "/submodels/QUlE";
            var forged = descriptor("AssetInterfacesDescription-forged", href);

            assertThat(new SubmodelFetcher(List.of(), () -> Optional.of("t")).fetch(forged)).isEmpty();
            assertThat(requests.get()).isZero();
            // switched off (or the endpoint is trusted): read as before
            assertThat(new SubmodelFetcher(List.of(), () -> Optional.of("t"), false).fetch(forged)).isPresent();
            assertThat(new SubmodelFetcher(List.of("http://127.0.0.1:" + server.getAddress().getPort()),
                    Optional::empty).fetch(forged)).isPresent();
            assertThat(requests.get()).isEqualTo(2);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void fullSyncThenEventsReadTheSubmodelFromTheRegistryNotFromThePayload() {
        var registry = mock(SubmodelRegistryClient.class);
        var fetcher = mock(SubmodelFetcher.class);
        var index = new TargetIndex();
        var seen = new AtomicReference<Set<String>>();
        index.addListener(seen::set);
        var a = UUID.randomUUID().toString();
        var b = UUID.randomUUID().toString();
        var da = descriptor(AidTargets.ID_PREFIX + a, "http://rm/a");
        var db = descriptor(AidTargets.ID_PREFIX + b, "http://rm/b");
        when(registry.streamAllSubmodelDescriptors(1000)).thenReturn(Stream.of(da, descriptor("DeviceInfo-" + a, "http://rm/d")));
        when(fetcher.fetch(da)).thenReturn(Optional.of(aid(a, spec("n__m", "10.0.0.1", 9100, List.of(PROM), AidSecurityScheme.NOSEC))));
        try (var discovery = new AidDiscovery(registry, fetcher, index, 1000, 4)) {
            discovery.fullSync();
            assertThat(index.all()).extracting(ScrapeTarget::hostPort).containsExactly("10.0.0.1:9100");
            assertThat(seen.get()).containsExactly(a);
            verify(fetcher, never()).fetch(descriptor("DeviceInfo-" + a, "http://rm/d"));

            // created: the payload claims a target, the registry's submodel is what counts
            var forged = aid(b, spec("n__m", "6.6.6.6", 1, List.of(PROM), AidSecurityScheme.NOSEC));
            when(registry.findSubmodelDescriptor(AidTargets.ID_PREFIX + b)).thenReturn(Optional.of(db));
            when(fetcher.fetch(db)).thenReturn(Optional.of(aid(b, spec("n__m", "10.0.0.2", 9100, List.of(PROM), AidSecurityScheme.NOSEC))));
            discovery.onEvent(new SubmodelEvent(Type.CREATED, "resource-management", forged.getId(), Optional.of(forged)));
            assertThat(index.all()).extracting(ScrapeTarget::hostPort).containsExactlyInAnyOrder("10.0.0.1:9100", "10.0.0.2:9100");

            // updated, but the descriptor is gone: removed
            when(registry.findSubmodelDescriptor(AidTargets.ID_PREFIX + a)).thenReturn(Optional.empty());
            discovery.onEvent(new SubmodelEvent(Type.UPDATED, "resource-management", AidTargets.ID_PREFIX + a, Optional.empty()));
            assertThat(seen.get()).containsExactly(b);

            discovery.onEvent(new SubmodelEvent(Type.DELETED, "resource-management", AidTargets.ID_PREFIX + b, Optional.empty()));
            assertThat(index.all()).isEmpty();
        }
    }

    @Test
    void theEndpointSpeaksHttpSd() {
        var group = PrometheusTargetsEndpoint.group(new ScrapeTarget("r1", "http", "10.0.0.5:9100", "/metrics", "node_exporter"));

        assertThat(group).isEqualTo(Map.of("targets", List.of("10.0.0.5:9100"), "labels", Map.of(
                "resource_id", "r1", "job", "node_exporter", "slm_service", "node_exporter",
                "__scheme__", "http", "__metrics_path__", "/metrics")));
    }

    @Test
    void platformResourcesFollowTheResourcesWithTargets() throws Exception {
        var registry = mock(SubmodelRegistryClient.class);
        var shells = mock(AasRepositoryClient.class);
        var shell = mock(AasServiceClient.class);
        when(shells.shell(anyString())).thenReturn(shell);
        var stale = descriptor("PlatformResources-old", "https://slm.example/monitoring/aas/submodels/x");
        var foreign = descriptor("PlatformResources-other", "http://elsewhere/submodels/x");
        when(registry.streamAllSubmodelDescriptors(1000)).thenReturn(Stream.of(stale, foreign));
        try (var registrar = new PlatformResourcesRegistrar(registry, shells, "https://slm.example/monitoring/aas/",
                Duration.ofHours(1))) {
            registrar.onResources(Set.of("r1"));
            registrar.flush();

            verify(registry).deleteSubmodelDescriptor("PlatformResources-old");
            verify(registry, never()).deleteSubmodelDescriptor("PlatformResources-other");
            verify(registry).upsertSubmodelDescriptor(any());
            verify(shell).postSubmodelReference(any());
            assertThat(registrar.submodelUrl("PlatformResources-r1"))
                    .isEqualTo("https://slm.example/monitoring/aas/submodels/UGxhdGZvcm1SZXNvdXJjZXMtcjE");

            registrar.onResources(Set.of());
            registrar.flush();
            verify(registry).deleteSubmodelDescriptor("PlatformResources-r1");
        }
    }
}
