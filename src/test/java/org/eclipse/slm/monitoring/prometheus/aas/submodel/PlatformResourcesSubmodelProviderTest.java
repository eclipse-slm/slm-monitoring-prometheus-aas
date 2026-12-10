package org.eclipse.slm.monitoring.prometheus.aas.submodel;

import org.eclipse.digitaltwin.aas4j.v3.model.Property;
import org.eclipse.digitaltwin.aas4j.v3.model.Submodel;
import org.eclipse.slm.aas.core.version.ApiVersion;
import org.eclipse.slm.aas.server.core.provider.RequestContext;
import org.eclipse.slm.common.accesscheck.ResourceAccessClient;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestTemplate;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

import static org.eclipse.slm.monitoring.prometheus.aas.submodel.FakePrometheus.RESOURCE_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PlatformResourcesSubmodelProviderTest {

    private final RequestContext ctx = RequestContext.builder().apiVersion(ApiVersion.V3_0).bearerToken("tok").build();

    private static PlatformResourcesSubmodelProvider provider(String host, int port, ResourceAccessClient access) {
        return new PlatformResourcesSubmodelProvider(host, port, new RestTemplate(), access);
    }

    /** An access check that lets the caller read only the given resources (all if none are given). */
    @SuppressWarnings("unchecked")
    static ResourceAccessClient allowOnly(String token, UUID... readable) {
        var all = readable.length == 0;
        var ids = List.of(readable);
        var access = mock(ResourceAccessClient.class);
        when(access.mayRead(any(), any())).thenAnswer(i -> token.equals(i.getArgument(0))
                && (all || ids.contains(i.<UUID>getArgument(1))));
        when(access.filterReadable(any(), anyCollection(), any())).thenAnswer(i -> {
            if (!token.equals(i.getArgument(0))) {
                return List.of();
            }
            var resourceIdOf = (Function<Object, Optional<UUID>>) i.getArgument(2);
            return ((Collection<Object>) i.getArgument(1)).stream()
                    .filter(item -> resourceIdOf.apply(item).map(id -> all || ids.contains(id)).orElse(false))
                    .toList();
        });
        return access;
    }

    private static ResourceAccessClient allowAll() {
        return allowOnly("tok");
    }

    private static String value(Submodel submodel, String idShort) {
        return submodel.getSubmodelElements().stream()
                .filter(e -> idShort.equals(e.getIdShort()))
                .map(e -> ((Property) e).getValue())
                .findFirst().orElse(null);
    }

    @Test
    void handlesOnlyPlatformResourcesIds() {
        var provider = provider("localhost", 9090, allowAll());

        assertTrue(provider.handles("PlatformResources-" + RESOURCE_ID));
        assertFalse(provider.handles("PlatformResources-"));
        assertFalse(provider.handles("PlatformResources-not-a-uuid"));
        assertFalse(provider.handles("PlatformResources-1-1-1-1-1"));
        assertFalse(provider.handles("PlatformResources-" + RESOURCE_ID + "\"}"));
        assertFalse(provider.handles("DeviceInfo-" + RESOURCE_ID));
        assertEquals("PlatformResources-" + RESOURCE_ID, provider.submodelId(RESOURCE_ID));
    }

    @Test
    void generatesSubmodelFromPrometheusMetrics() {
        try (var prometheus = new FakePrometheus(true)) {
            var provider = provider("127.0.0.1", prometheus.port(), allowAll());

            var submodel = provider.getSubmodel("PlatformResources-" + RESOURCE_ID, ctx).orElseThrow();

            assertEquals("PlatformResources-" + RESOURCE_ID, submodel.getId());
            assertEquals("PlatformResources", submodel.getIdShort());
            assertEquals("Ubuntu 22.04", value(submodel, PlatformResourcesSubmodel.OSID));
            assertEquals("x86_64", value(submodel, PlatformResourcesSubmodel.PROARCID));
            assertEquals("8000.0", value(submodel, PlatformResourcesSubmodel.MEMTOTALID));
            // (1 - available / total) * 100 of the last sample
            assertEquals("50.0", value(submodel, PlatformResourcesSubmodel.ALLOCATEDMEMORYID));
            assertEquals("20.5", value(submodel, PlatformResourcesSubmodel.CPULOADID));
            assertTrue(value(submodel, PlatformResourcesSubmodel.CPULOADHISTOGRAMID).contains("\"CPULoad\":[10.5,20.5]"));
            assertTrue(value(submodel, PlatformResourcesSubmodel.ALLOCATEDMEMORYHISTOGRAMID).contains("\"AllocatedMemory\""));

            assertEquals(3, prometheus.queries().size());
            assertEquals("{resource_id=\"" + RESOURCE_ID + "\"}", prometheus.queries().get(0));
            // Scrape interval 60 s: histograms over 10 minutes, irate() over a window with at least two samples
            assertEquals("node_memory_MemAvailable_bytes{resource_id=\"" + RESOURCE_ID + "\"}[10m]",
                    prometheus.queries().get(1));
            assertEquals("(100-(avg(irate(node_cpu_seconds_total{mode=\"idle\", resource_id=\"" + RESOURCE_ID
                    + "\"}[3m]))*100))[10m:1m]", prometheus.queries().get(2));
        }
    }

    @Test
    void hasNoSubmodelWithoutMetrics() {
        try (var prometheus = new FakePrometheus(false)) {
            var provider = provider("127.0.0.1", prometheus.port(), allowAll());

            assertTrue(provider.getSubmodel("PlatformResources-" + RESOURCE_ID, ctx).isEmpty());
            assertEquals(1, prometheus.queries().size());
        }
    }

    @Test
    void listsOnlyResourcesWithMetrics() {
        try (var prometheus = new FakePrometheus(true)) {
            var provider = provider("127.0.0.1", prometheus.port(), allowAll());

            var page = provider.listSubmodels(null, null, ctx);

            // the label value "not-a-uuid" is skipped
            assertEquals(1, page.items().size());
            assertEquals("PlatformResources-" + RESOURCE_ID, page.items().get(0).getId());
        }
        try (var prometheus = new FakePrometheus(false)) {
            var provider = provider("127.0.0.1", prometheus.port(), allowAll());

            assertTrue(provider.listSubmodels(null, null, ctx).items().isEmpty());
        }
    }

    @Test
    void listsNothingWhenPrometheusIsNotReachable() {
        var provider = provider("127.0.0.1", 1, allowAll());

        assertTrue(provider.listSubmodels(null, null, ctx).items().isEmpty());
    }

    @Test
    void foreignIdIsEmpty() {
        var provider = provider("localhost", 9090, allowAll());

        assertTrue(provider.getSubmodel("Other-" + RESOURCE_ID, ctx).isEmpty());
    }

    @Test
    void servesNothingTheCallerMayNotRead() {
        try (var prometheus = new FakePrometheus(true)) {
            var provider = provider("127.0.0.1", prometheus.port(), allowOnly("tok", UUID.randomUUID()));

            assertTrue(provider.getSubmodel("PlatformResources-" + RESOURCE_ID, ctx).isEmpty());
            assertTrue(provider.listSubmodels(null, null, ctx).items().isEmpty());
            var otherCaller = RequestContext.builder().apiVersion(ApiVersion.V3_0).bearerToken("other").build();
            var allowed = provider("127.0.0.1", prometheus.port(), allowAll());
            assertTrue(allowed.getSubmodel("PlatformResources-" + RESOURCE_ID, otherCaller).isEmpty());
            // the metrics of resources the caller may not read are not even queried (only the list of resource ids)
            assertTrue(prometheus.queries().stream().noneMatch(q -> q.contains(RESOURCE_ID)), prometheus.queries()::toString);
        }
    }

    @Test
    void servesNothingWithoutAccessCheck() {
        try (var prometheus = new FakePrometheus(true)) {
            var provider = provider("127.0.0.1", prometheus.port(), null);

            assertTrue(provider.getSubmodel("PlatformResources-" + RESOURCE_ID, ctx).isEmpty());
            assertTrue(provider.listSubmodels(null, null, ctx).items().isEmpty());
        }
    }
}
