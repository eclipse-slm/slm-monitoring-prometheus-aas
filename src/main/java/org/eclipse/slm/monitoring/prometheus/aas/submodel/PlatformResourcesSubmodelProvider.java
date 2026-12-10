package org.eclipse.slm.monitoring.prometheus.aas.submodel;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;
import org.eclipse.digitaltwin.aas4j.v3.model.Submodel;
import org.eclipse.slm.aas.core.paging.Page;
import org.eclipse.slm.aas.core.paging.PageRequest;
import org.eclipse.slm.aas.server.core.provider.RequestContext;
import org.eclipse.slm.aas.server.core.provider.SubmodelFilter;
import org.eclipse.slm.aas.server.core.provider.TypedSubmodelProvider;
import org.eclipse.slm.common.accesscheck.ResourceAccessClient;
import org.springframework.beans.factory.ObjectProvider;
import org.eclipse.slm.monitoring.prometheus.aas.query.RangeVectorResult;
import org.eclipse.slm.monitoring.prometheus.aas.query.VectorResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Serves the PlatformResources submodel of the resources Prometheus holds metrics for, generated from these metrics.
 * The submodel id is {@code PlatformResources-<resourceId>}. A resource without metrics has no submodel (404) and is
 * not listed.
 * <p>
 * Only callers who may read the resource get its submodel, others get 404 and do not see it in the list; the
 * Resource Management decides ({@link ResourceAccessClient}, with the caller's token). Without a configured access
 * check ({@code slm.access-check.resource-management-url}) no submodel is served.
 */
@Component
public class PlatformResourcesSubmodelProvider extends TypedSubmodelProvider<String> {

    public static final String ID_PREFIX = "PlatformResources-";

    /**
     * Time span of the memory and CPU histograms. Prometheus scrapes the resources every 60 s (job {@code slm} of
     * slm-stack/prometheus), so the histograms hold one value per minute.
     */
    static final String HISTORY = "10m";
    static final String HISTORY_STEP = "1m";
    /** Window of irate(): at least two samples at a scrape interval of 60 s (range selectors are left-open). */
    static final String RATE_WINDOW = "3m";

    private final static Logger LOG = LoggerFactory.getLogger(PlatformResourcesSubmodelProvider.class);

    private final String prometheusHost;
    private final int prometheusPort;
    private final RestTemplate restTemplate;

    private final ResourceAccessClient resourceAccess;

    @Autowired
    PlatformResourcesSubmodelProvider(
            @Value("${prometheus.host}") String prometheusHost,
            @Value("${prometheus.port}") int prometheusPort,
            ObjectProvider<ResourceAccessClient> resourceAccess) {
        this(prometheusHost, prometheusPort, new RestTemplate(), resourceAccess.getIfAvailable());
        if (this.resourceAccess == null) {
            LOG.warn("No access check configured (slm.access-check.resource-management-url): serving no "
                    + "PlatformResources submodels");
        }
    }

    PlatformResourcesSubmodelProvider(String prometheusHost, int prometheusPort, RestTemplate restTemplate,
                                      ResourceAccessClient resourceAccess) {
        super(ID_PREFIX);
        this.prometheusHost = prometheusHost;
        this.prometheusPort = prometheusPort;
        this.restTemplate = restTemplate;
        this.resourceAccess = resourceAccess;
    }

    @Override
    protected Optional<String> parseKey(String resourceId) {
        // Resource ids are UUIDs; anything else is not this provider's id (and never reaches the PromQL query)
        try {
            var uuid = UUID.fromString(resourceId);
            return uuid.toString().equalsIgnoreCase(resourceId) ? Optional.of(uuid.toString()) : Optional.empty();
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    @Override
    protected String formatKey(String resourceId) {
        return resourceId;
    }

    @Override
    protected Optional<Submodel> generate(String resourceId, RequestContext ctx) {
        // 404 like a resource without metrics: the answer does not tell which resources exist
        if (resourceAccess == null
                || !resourceAccess.mayRead(ctx.bearerToken().orElse(null), UUID.fromString(resourceId))) {
            return Optional.empty();
        }
        return createSubmodel(resourceId);
    }

    /** All resources that have a {@code resource_id} label in Prometheus (valid resource ids only). */
    @Override
    public Page<Submodel> listSubmodels(SubmodelFilter filter, PageRequest page, RequestContext ctx) {
        List<String> resourceIds;
        try {
            resourceIds = monitoredResourceIds();
        } catch (RestClientException e) {
            LOG.warn("Prometheus not reachable, listing no PlatformResources submodels: {}", e.getMessage());
            return Page.empty();
        }
        if (resourceAccess == null) {
            return Page.empty();
        }
        // one access check for the whole list, before the metrics of each resource are queried
        var readable = resourceAccess.filterReadable(ctx.bearerToken().orElse(null), resourceIds,
                id -> Optional.of(UUID.fromString(id)));
        var submodels = readable.stream()
                .map(this::createSubmodel)
                .flatMap(Optional::stream)
                .toList();
        return Page.last(submodels);
    }

    List<String> monitoredResourceIds() {
        try {
            var url = new URI("http", null, prometheusHost, prometheusPort, "/api/v1/label/resource_id/values", null, null);
            var result = restTemplate.getForObject(url, Map.class);
            if (result == null || !(result.get("data") instanceof List<?> values)) {
                return List.of();
            }
            return values.stream()
                    .map(String::valueOf)
                    .map(this::parseKey)
                    .flatMap(Optional::stream)
                    .sorted()
                    .toList();
        } catch (URISyntaxException e) {
            throw new RuntimeException(e);
        }
    }

    /** @return the submodel, or empty if Prometheus holds no metrics for the resource */
    Optional<Submodel> createSubmodel(String resourceId) {
        var objectMapper = JsonMapper.builder().build();
        var submodel = new PlatformResourcesSubmodel(submodelId(resourceId));

        try {
            var queryUrl = new URI("http", null, prometheusHost, prometheusPort, "/api/v1/query", "query={resource_id=\"" + resourceId + "\"}", null);
            var result = restTemplate.getForObject(queryUrl, VectorResult.class);

            if (result.data().result().size() == 0) {
                LOG.info("No prometheus metrics found for resource '{}', no submodel", resourceId);
                return Optional.empty();
            }

            float memTotalBytes = 1;
            for (VectorResult.Data.Vector vector : result.data().result()) {
                var metric = vector.metric();
                switch (metric.get("__name__")) {
                    case "node_os_info" -> submodel.setOS(metric.get("pretty_name"));
                    case "node_uname_info" -> submodel.setProArc(metric.get("machine"));
                    case "node_memory_MemTotal_bytes" -> {
                        memTotalBytes = Float.parseFloat((String) vector.value().get(1));
                        submodel.setMemTotal(memTotalBytes / 1000);
                    }
                }
            }

            queryUrl = new URI("http", null, prometheusHost, prometheusPort, "/api/v1/query", "query=node_memory_MemAvailable_bytes{resource_id=\"" + resourceId + "\"}[" + HISTORY + "]", null);
            var rangeResult = restTemplate.getForObject(queryUrl, RangeVectorResult.class);
            if (rangeResult.data().result().size() > 0) {
                RangeVectorResult.Data.Vector vector = rangeResult.data().result().get(0);
                List<Float> allocatedMemoryHistogram = new ArrayList<>();
                for (List<Object> value : vector.values()) {
                    float availableMemoryBytes = Float.parseFloat((String) value.get(1));
                    allocatedMemoryHistogram.add((1 - availableMemoryBytes / memTotalBytes) * 100);
                }
                var graphDefinition = Map.of("AllocatedMemory", allocatedMemoryHistogram);
                submodel.setAllocatedMemoryHistogram(objectMapper.writeValueAsString(graphDefinition));
                submodel.setAllocatedMemory(allocatedMemoryHistogram.get(allocatedMemoryHistogram.size() - 1));
            }

            queryUrl = new URI("http", null, prometheusHost, prometheusPort, "/api/v1/query", "query=(100-(avg(irate(node_cpu_seconds_total{mode=\"idle\", resource_id=\"" + resourceId + "\"}[" + RATE_WINDOW + "]))*100))[" + HISTORY + ":" + HISTORY_STEP + "]", null);
            rangeResult = restTemplate.getForObject(queryUrl, RangeVectorResult.class);
            if (rangeResult.data().result().size() > 0) {
                RangeVectorResult.Data.Vector vector = rangeResult.data().result().get(0);
                List<Float> utilizedCPUHistogram = new ArrayList<>();
                for (List<Object> value : vector.values()) {
                    float utilizedCPU = Float.parseFloat((String) value.get(1));
                    utilizedCPUHistogram.add(utilizedCPU);
                }
                var graphDefinition = Map.of("CPULoad", utilizedCPUHistogram);
                submodel.setCPULoadHistogram(objectMapper.writeValueAsString(graphDefinition));
                submodel.setCPULoad(utilizedCPUHistogram.get(utilizedCPUHistogram.size() - 1));
            }

            return Optional.of(submodel);
        } catch (JacksonException e) {
            LOG.error(e.getMessage());
            throw new RuntimeException(e);
        } catch (URISyntaxException e) {
            throw new RuntimeException(e);
        }
    }
}
