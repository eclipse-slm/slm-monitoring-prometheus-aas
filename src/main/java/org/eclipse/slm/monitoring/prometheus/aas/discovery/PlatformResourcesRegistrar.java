package org.eclipse.slm.monitoring.prometheus.aas.discovery;

import org.eclipse.digitaltwin.aas4j.v3.model.KeyTypes;
import org.eclipse.digitaltwin.aas4j.v3.model.ReferenceTypes;
import org.eclipse.digitaltwin.aas4j.v3.model.impl.DefaultEndpoint;
import org.eclipse.digitaltwin.aas4j.v3.model.impl.DefaultKey;
import org.eclipse.digitaltwin.aas4j.v3.model.impl.DefaultProtocolInformation;
import org.eclipse.digitaltwin.aas4j.v3.model.impl.DefaultReference;
import org.eclipse.digitaltwin.aas4j.v3.model.impl.DefaultSubmodelDescriptor;
import org.eclipse.slm.aas.clients.core.error.ConflictException;
import org.eclipse.slm.aas.clients.core.error.NotFoundException;
import org.eclipse.slm.aas.clients.shellrepository.AasRepositoryClient;
import org.eclipse.slm.aas.clients.submodelregistry.SubmodelDescriptorNotFoundException;
import org.eclipse.slm.aas.clients.submodelregistry.SubmodelRegistryClient;
import org.eclipse.slm.aas.core.id.IdEncoder;
import org.eclipse.slm.monitoring.prometheus.aas.submodel.PlatformResourcesSubmodelProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Registers the PlatformResources submodel of every resource with scrape targets (descriptor in the Submodel Registry,
 * endpoint: this service, and the reference at the resource shell) and removes it when the resource has no targets
 * anymore. Debounced; works with diffs; the first run after the full synchronization reconciles with the registry.
 */
public class PlatformResourcesRegistrar implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(PlatformResourcesRegistrar.class);
    public static final String SEMANTIC_ID = "https://eclipse.dev/slm/aas/sm/PlatformResources";
    static final String SHELL_ID_PREFIX = "Resource_";

    private final SubmodelRegistryClient registry;
    private final AasRepositoryClient shells;
    private final String deploymentUrl;
    private final Duration debounce;
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(
            r -> Thread.ofPlatform().daemon().name("platform-resources").unstarted(r));
    private final Set<String> registered = new HashSet<>();
    private volatile Set<String> wanted = Set.of();
    private ScheduledFuture<?> pending;
    private boolean reconciled;

    public PlatformResourcesRegistrar(SubmodelRegistryClient registry, AasRepositoryClient shells, String deploymentUrl,
                                      Duration debounce) {
        this.registry = registry;
        this.shells = shells;
        this.deploymentUrl = deploymentUrl.endsWith("/") ? deploymentUrl.substring(0, deploymentUrl.length() - 1) : deploymentUrl;
        this.debounce = debounce;
    }

    /** The resources that have targets now; applied after the debounce delay. */
    public synchronized void onResources(Set<String> resourceIds) {
        wanted = Set.copyOf(resourceIds);
        if (pending != null) {
            pending.cancel(false);
        }
        pending = worker.schedule(this::apply, debounce.toMillis(), TimeUnit.MILLISECONDS);
    }

    String submodelUrl(String submodelId) {
        return deploymentUrl + "/submodels/" + IdEncoder.encode(submodelId);
    }

    void apply() {
        var target = wanted;
        try {
            if (!reconciled) {
                registered.clear();
                registry.streamAllSubmodelDescriptors(1000)
                        .filter(d -> d.getId() != null && d.getId().startsWith(PlatformResourcesSubmodelProvider.ID_PREFIX))
                        .filter(d -> SubmodelFetcher.href(d).map(h -> h.startsWith(deploymentUrl + "/")).orElse(false))
                        .forEach(d -> registered.add(d.getId().substring(PlatformResourcesSubmodelProvider.ID_PREFIX.length())));
                reconciled = true;
            }
            for (var id : Set.copyOf(registered)) {
                if (!target.contains(id) && deregister(id)) {
                    registered.remove(id);
                }
            }
            for (var id : target) {
                if (!registered.contains(id) && register(id)) {
                    registered.add(id);
                }
            }
        } catch (RuntimeException e) {
            LOG.warn("Updating the PlatformResources registrations failed, retrying with the next change: {}", e.toString());
            reconciled = false;
        }
    }

    private boolean register(String resourceId) {
        var submodelId = PlatformResourcesSubmodelProvider.ID_PREFIX + resourceId;
        try {
            registry.upsertSubmodelDescriptor(new DefaultSubmodelDescriptor.Builder()
                    .id(submodelId)
                    .idShort("PlatformResources")
                    .semanticId(new DefaultReference.Builder().type(ReferenceTypes.EXTERNAL_REFERENCE)
                            .keys(new DefaultKey.Builder().type(KeyTypes.GLOBAL_REFERENCE).value(SEMANTIC_ID).build())
                            .build())
                    .endpoints(new DefaultEndpoint.Builder()._interface("SUBMODEL-3.0")
                            .protocolInformation(new DefaultProtocolInformation.Builder()
                                    .endpointProtocol(deploymentUrl.startsWith("https") ? "https" : "http")
                                    .href(submodelUrl(submodelId)).build())
                            .build())
                    .build());
            try {
                shells.shell(SHELL_ID_PREFIX + resourceId).postSubmodelReference(new DefaultReference.Builder()
                        .type(ReferenceTypes.MODEL_REFERENCE)
                        .keys(new DefaultKey.Builder().type(KeyTypes.SUBMODEL).value(submodelId).build())
                        .build());
            } catch (ConflictException alreadyThere) {
                // reference exists
            } catch (NotFoundException noShell) {
                LOG.debug("No shell for resource {}, PlatformResources only registered", resourceId);
            }
            LOG.info("Registered PlatformResources of resource {}", resourceId);
            return true;
        } catch (RuntimeException e) {
            LOG.warn("Registering PlatformResources of resource {} failed: {}", resourceId, e.toString());
            return false;
        }
    }

    private boolean deregister(String resourceId) {
        var submodelId = PlatformResourcesSubmodelProvider.ID_PREFIX + resourceId;
        try {
            try {
                registry.deleteSubmodelDescriptor(submodelId);
            } catch (SubmodelDescriptorNotFoundException alreadyGone) {
                // done
            }
            try {
                shells.shell(SHELL_ID_PREFIX + resourceId).deleteSubmodelReference(submodelId);
            } catch (NotFoundException alreadyGone) {
                // done
            }
            LOG.info("Removed PlatformResources of resource {}", resourceId);
            return true;
        } catch (RuntimeException e) {
            LOG.warn("Removing PlatformResources of resource {} failed: {}", resourceId, e.toString());
            return false;
        }
    }

    /** Waits for pending work (tests). */
    void flush() throws Exception {
        synchronized (this) {
            if (pending != null) {
                pending.cancel(false);
                pending = null;
            }
        }
        worker.submit(this::apply).get(30, TimeUnit.SECONDS);
    }

    @Override
    public void close() {
        worker.shutdownNow();
    }
}
