package org.eclipse.slm.monitoring.prometheus.aas.submodel;

import org.eclipse.digitaltwin.aas4j.v3.model.Property;
import org.eclipse.digitaltwin.aas4j.v3.model.Submodel;
import org.eclipse.slm.aas.core.version.ApiVersion;
import org.eclipse.slm.aas.server.core.provider.RequestContext;
import org.junit.jupiter.api.Test;

import static org.eclipse.slm.monitoring.prometheus.aas.submodel.FakePrometheus.RESOURCE_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlatformResourcesSubmodelProviderTest {

    private final RequestContext ctx = RequestContext.builder().apiVersion(ApiVersion.V3_0).build();

    private static String value(Submodel submodel, String idShort) {
        return submodel.getSubmodelElements().stream()
                .filter(e -> idShort.equals(e.getIdShort()))
                .map(e -> ((Property) e).getValue())
                .findFirst().orElse(null);
    }

    @Test
    void handlesOnlyPlatformResourcesIds() {
        var provider = new PlatformResourcesSubmodelProvider("localhost", 9090);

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
            var provider = new PlatformResourcesSubmodelProvider("127.0.0.1", prometheus.port());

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
        }
    }

    @Test
    void hasNoSubmodelWithoutMetrics() {
        try (var prometheus = new FakePrometheus(false)) {
            var provider = new PlatformResourcesSubmodelProvider("127.0.0.1", prometheus.port());

            assertTrue(provider.getSubmodel("PlatformResources-" + RESOURCE_ID, ctx).isEmpty());
            assertEquals(1, prometheus.queries().size());
        }
    }

    @Test
    void listsOnlyResourcesWithMetrics() {
        try (var prometheus = new FakePrometheus(true)) {
            var provider = new PlatformResourcesSubmodelProvider("127.0.0.1", prometheus.port());

            var page = provider.listSubmodels(null, null, ctx);

            // the label value "not-a-uuid" is skipped
            assertEquals(1, page.items().size());
            assertEquals("PlatformResources-" + RESOURCE_ID, page.items().get(0).getId());
        }
        try (var prometheus = new FakePrometheus(false)) {
            var provider = new PlatformResourcesSubmodelProvider("127.0.0.1", prometheus.port());

            assertTrue(provider.listSubmodels(null, null, ctx).items().isEmpty());
        }
    }

    @Test
    void listsNothingWhenPrometheusIsNotReachable() {
        var provider = new PlatformResourcesSubmodelProvider("127.0.0.1", 1);

        assertTrue(provider.listSubmodels(null, null, ctx).items().isEmpty());
    }

    @Test
    void foreignIdIsEmpty() {
        var provider = new PlatformResourcesSubmodelProvider("localhost", 9090);

        assertTrue(provider.getSubmodel("Other-" + RESOURCE_ID, ctx).isEmpty());
    }
}
