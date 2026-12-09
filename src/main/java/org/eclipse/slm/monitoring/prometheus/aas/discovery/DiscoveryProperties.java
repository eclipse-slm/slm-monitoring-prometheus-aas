package org.eclipse.slm.monitoring.prometheus.aas.discovery;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

/**
 * Settings of the discovery of scrape targets ({@code slm.monitoring.discovery.*}).
 *
 * @param enabled          whether targets are discovered at all
 * @param submodelRegistryUrl the Submodel Registry
 * @param aasRepositoryUrl the AAS Repository (references of the PlatformResources submodels)
 * @param trustedEndpoints base URLs of submodel endpoints that get the service account's token, each optionally
 *                         followed by {@code =<url>}: the base under which the endpoint is reached from here (e.g. the
 *                         external URL of the Resource Management and its internal one)
 * @param onlyTrustedSources whether AID submodels are only read from the trusted endpoints (default true): the
 *                         Submodel Registry has no authentication, so a foreign descriptor could otherwise add targets
 * @param pageSize         descriptors per registry page
 * @param fetchParallelism submodels read in parallel during a full synchronization
 * @param registerPlatformResources whether the PlatformResources submodels are registered for resources with targets
 */
@ConfigurationProperties("slm.monitoring.discovery")
public record DiscoveryProperties(Boolean enabled, String submodelRegistryUrl, String aasRepositoryUrl,
                                  List<String> trustedEndpoints, Boolean onlyTrustedSources, Integer pageSize, Integer fetchParallelism,
                                  Boolean registerPlatformResources) {

    public DiscoveryProperties {
        enabled = enabled == null || enabled;
        trustedEndpoints = trustedEndpoints == null ? List.of() : List.copyOf(trustedEndpoints);
        onlyTrustedSources = onlyTrustedSources == null || onlyTrustedSources;
        pageSize = pageSize == null ? 1000 : pageSize;
        fetchParallelism = fetchParallelism == null ? 16 : fetchParallelism;
        registerPlatformResources = registerPlatformResources == null || registerPlatformResources;
    }
}
