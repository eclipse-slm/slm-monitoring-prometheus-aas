package org.eclipse.slm.monitoring.prometheus.aas.api;

import org.eclipse.slm.aas.core.version.ApiVersion;
import org.eclipse.slm.aas.server.core.endpoint.AasEndpoint;
import org.eclipse.slm.monitoring.prometheus.aas.submodel.PlatformResourcesSubmodelProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class AasServerConfiguration {

    /**
     * The submodel repository of the service at the root of its context path ({@code /submodels/{id}}). The SLM
     * stack's BaSyx servers (2.0.0-milestone) speak API V3.0.
     */
    @Bean
    public AasEndpoint monitoringEndpoint(PlatformResourcesSubmodelProvider platformResources) {
        return AasEndpoint.builder("")
                .apiVersion(ApiVersion.V3_0)
                .submodels(platformResources)
                .build();
    }
}
