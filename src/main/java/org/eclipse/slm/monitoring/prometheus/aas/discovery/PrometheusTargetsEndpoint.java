package org.eclipse.slm.monitoring.prometheus.aas.discovery;

import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The scrape targets in the format of Prometheus' HTTP service discovery
 * ({@code /actuator/prometheus-targets} on the management port, which is neither published nor routed).
 */
@Endpoint(id = "prometheus-targets")
public class PrometheusTargetsEndpoint {

    private final TargetIndex index;

    public PrometheusTargetsEndpoint(TargetIndex index) {
        this.index = index;
    }

    @ReadOperation
    public List<Map<String, Object>> targets() {
        return index.all().stream()
                .sorted(java.util.Comparator.comparing(ScrapeTarget::resourceId).thenComparing(ScrapeTarget::service)
                        .thenComparing(ScrapeTarget::hostPort))
                .map(PrometheusTargetsEndpoint::group).toList();
    }

    static Map<String, Object> group(ScrapeTarget t) {
        var labels = new LinkedHashMap<String, String>();
        labels.put("resource_id", t.resourceId());
        labels.put("job", t.service());
        labels.put("slm_service", t.service());
        labels.put("__scheme__", t.scheme());
        labels.put("__metrics_path__", t.metricsPath());
        var group = new LinkedHashMap<String, Object>();
        group.put("targets", List.of(t.hostPort()));
        group.put("labels", labels);
        return group;
    }
}
