package org.eclipse.slm.monitoring.prometheus.aas.discovery;

/**
 * A Prometheus scrape target taken from the AID of a resource.
 *
 * @param resourceId  the resource (label {@code resource_id})
 * @param scheme      http or https
 * @param hostPort    {@code host:port} (IPv6 in brackets)
 * @param metricsPath the path of the metrics
 * @param service     the service the interface belongs to (labels {@code job} and {@code slm_service})
 */
public record ScrapeTarget(String resourceId, String scheme, String hostPort, String metricsPath, String service) {
}
