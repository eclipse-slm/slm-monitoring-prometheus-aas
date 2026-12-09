package org.eclipse.slm.monitoring.prometheus.aas.discovery;

import org.eclipse.slm.aas.clients.events.SubmodelEventSubscriber;
import org.eclipse.slm.aas.clients.shellrepository.AasRepositoryClient;
import org.eclipse.slm.aas.clients.submodelregistry.SubmodelRegistryClient;
import org.eclipse.slm.aas.core.version.ApiVersion;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.web.client.RestClient;

import java.time.Clock;
import java.time.Duration;
import java.util.UUID;

/** Discovery of the scrape targets from the AIDs of the resources (see {@link AidDiscovery}). */
@Configuration
@EnableConfigurationProperties({DiscoveryProperties.class, ClientCredentialsTokens.Settings.class,
        DiscoveryConfiguration.EventsSettings.class})
@ConditionalOnBooleanProperty(name = "slm.monitoring.discovery.enabled", matchIfMissing = true)
public class DiscoveryConfiguration {

    private static final Logger LOG = LoggerFactory.getLogger(DiscoveryConfiguration.class);

    /**
     * The MQTT broker of the AAS servers ({@code slm.aas.events.*}).
     *
     * @param enabled  whether events are received; without them targets change only at start
     * @param url      e.g. {@code tcp://aas-broker:1884}
     * @param username user
     * @param password password
     */
    @ConfigurationProperties("slm.aas.events")
    public record EventsSettings(Boolean enabled, String url, String username, String password) {
        public EventsSettings {
            enabled = enabled != null && enabled;
        }

        @Override
        public String toString() {
            return "EventsSettings[enabled=" + enabled + ", url=" + url + ", username=" + username + "]";
        }
    }

    @Bean
    public SubmodelRegistryClient discoverySubmodelRegistryClient(DiscoveryProperties properties) {
        return SubmodelRegistryClient.builder(properties.submodelRegistryUrl()).apiVersion(ApiVersion.V3_0).build();
    }

    @Bean
    public AasRepositoryClient discoveryAasRepositoryClient(DiscoveryProperties properties) {
        return AasRepositoryClient.builder(properties.aasRepositoryUrl()).apiVersion(ApiVersion.V3_0).build();
    }

    @Bean
    public ClientCredentialsTokens clientCredentialsTokens(ClientCredentialsTokens.Settings settings,
                                                           ObjectProvider<RestClient.Builder> http) {
        return new ClientCredentialsTokens(settings, http.getIfAvailable(RestClient::builder), Clock.systemUTC());
    }

    @Bean
    public SubmodelFetcher submodelFetcher(DiscoveryProperties properties, ClientCredentialsTokens tokens) {
        return new SubmodelFetcher(properties.trustedEndpoints(), tokens, properties.onlyTrustedSources());
    }

    @Bean(destroyMethod = "close")
    public AidDiscovery aidDiscovery(SubmodelRegistryClient discoverySubmodelRegistryClient, SubmodelFetcher fetcher,
                                     TargetIndex index, DiscoveryProperties properties) {
        return new AidDiscovery(discoverySubmodelRegistryClient, fetcher, index, properties.pageSize(),
                properties.fetchParallelism());
    }

    @Bean
    public PrometheusTargetsEndpoint prometheusTargetsEndpoint(TargetIndex index) {
        return new PrometheusTargetsEndpoint(index);
    }

    @Bean(destroyMethod = "close")
    @ConditionalOnBooleanProperty(name = "slm.monitoring.discovery.register-platform-resources", matchIfMissing = true)
    public PlatformResourcesRegistrar platformResourcesRegistrar(SubmodelRegistryClient discoverySubmodelRegistryClient,
                                                                 AasRepositoryClient discoveryAasRepositoryClient,
                                                                 TargetIndex index,
                                                                 @Value("${deployment.url}") String deploymentUrl) {
        var registrar = new PlatformResourcesRegistrar(discoverySubmodelRegistryClient, discoveryAasRepositoryClient,
                deploymentUrl, Duration.ofSeconds(5));
        index.addListener(registrar::onResources);
        return registrar;
    }

    @Bean(destroyMethod = "close")
    @ConditionalOnBooleanProperty(name = "slm.aas.events.enabled")
    public SubmodelEventSubscriber submodelEventSubscriber(EventsSettings events, AidDiscovery discovery) {
        return new SubmodelEventSubscriber(new SubmodelEventSubscriber.Settings(events.url(),
                "prometheus-aas-" + UUID.randomUUID().toString().substring(0, 8), events.username(), events.password(), 1),
                discovery);
    }

    /** Full synchronization at start (in the background), then the events. */
    @EventListener(ApplicationReadyEvent.class)
    public void start(ApplicationReadyEvent event) {
        var context = event.getApplicationContext();
        var discovery = context.getBean(AidDiscovery.class);
        var subscriber = context.getBeanProvider(SubmodelEventSubscriber.class).getIfAvailable();
        Thread.ofPlatform().daemon().name("aid-initial-sync").start(() -> {
            discovery.fullSync();
            if (subscriber != null) {
                subscriber.start();
            } else {
                LOG.warn("slm.aas.events.enabled is false: scrape targets are only discovered at start");
            }
        });
    }
}
