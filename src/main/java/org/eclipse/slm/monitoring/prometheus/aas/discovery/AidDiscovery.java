package org.eclipse.slm.monitoring.prometheus.aas.discovery;

import org.eclipse.digitaltwin.aas4j.v3.model.SubmodelDescriptor;
import org.eclipse.slm.aas.clients.events.SubmodelEvent;
import org.eclipse.slm.aas.clients.events.SubmodelEventSubscriber;
import org.eclipse.slm.aas.clients.submodelregistry.SubmodelRegistryClient;
import org.eclipse.slm.aas.core.events.SubmodelRepositoryTopics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Finds the scrape targets: a full synchronization over the Submodel Registry at start and after every (re)connection
 * to the MQTT broker, and in between the submodel events. There is no periodic polling.
 *
 * <p>The payload of an event is never used as source of targets: it only says which submodel changed; the submodel is
 * read where its descriptor in the registry points. A forged event can at most cause a read.
 */
public class AidDiscovery implements SubmodelEventSubscriber.Listener, AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(AidDiscovery.class);
    static final String AID_SEMANTIC_ID_PREFIX = "https://admin-shell.io/idta/AssetInterfacesDescription/";

    private final SubmodelRegistryClient registry;
    private final SubmodelFetcher fetcher;
    private final TargetIndex index;
    private final int pageSize;
    private final ExecutorService fetchPool;
    private volatile boolean synced;

    public AidDiscovery(SubmodelRegistryClient registry, SubmodelFetcher fetcher, TargetIndex index, int pageSize,
                        int fetchParallelism) {
        this.registry = registry;
        this.fetcher = fetcher;
        this.index = index;
        this.pageSize = pageSize;
        this.fetchPool = Executors.newFixedThreadPool(Math.max(1, fetchParallelism),
                r -> Thread.ofPlatform().daemon().name("aid-fetch").unstarted(r));
    }

    public boolean isSynced() {
        return synced;
    }

    static boolean isAidDescriptor(SubmodelDescriptor d) {
        if (d.getId() == null || AidTargets.resourceId(d.getId()).isEmpty()) {
            return false;
        }
        var semanticId = d.getSemanticId();
        if (semanticId == null || semanticId.getKeys() == null || semanticId.getKeys().isEmpty()) {
            return true;    // the id alone identifies it
        }
        return semanticId.getKeys().get(0).getValue().startsWith(AID_SEMANTIC_ID_PREFIX);
    }

    /** Reads all AID submodels the registry lists and replaces the index. Failures keep the current index. */
    public synchronized void fullSync() {
        var started = System.nanoTime();
        try {
            List<SubmodelDescriptor> descriptors = registry.streamAllSubmodelDescriptors(pageSize)
                    .filter(AidDiscovery::isAidDescriptor).toList();
            var futures = new HashMap<String, Future<List<ScrapeTarget>>>();
            for (var d : descriptors) {
                Callable<List<ScrapeTarget>> read = () -> fetcher.fetch(d).map(AidTargets::of).orElse(List.of());
                futures.put(d.getId(), fetchPool.submit(read));
            }
            var result = new HashMap<String, List<ScrapeTarget>>();
            for (Map.Entry<String, Future<List<ScrapeTarget>>> f : futures.entrySet()) {
                try {
                    result.put(f.getKey(), f.getValue().get());
                } catch (Exception e) {
                    LOG.debug("Reading AID {} failed: {}", f.getKey(), e.toString());
                }
            }
            index.replaceAll(result);
            synced = true;
            LOG.info("Full synchronization: {} AID descriptors, {} targets of {} resources in {} ms", descriptors.size(),
                    index.all().size(), index.resourceIds().size(), (System.nanoTime() - started) / 1_000_000);
        } catch (RuntimeException e) {
            LOG.warn("Full synchronization over the Submodel Registry failed, keeping {} targets: {}",
                    index.all().size(), e.toString());
        }
    }

    @Override
    public void onConnected(boolean reconnect) {
        fullSync();
    }

    @Override
    public synchronized void onEvent(SubmodelEvent event) {
        var submodelId = event.submodelId();
        if (AidTargets.resourceId(submodelId).isEmpty()) {
            return;
        }
        if (event.semanticId().isPresent() && !event.semanticId().get().startsWith(AID_SEMANTIC_ID_PREFIX)) {
            return;
        }
        if (event.type() == SubmodelRepositoryTopics.Type.DELETED) {
            index.remove(submodelId);
            LOG.info("AID {} deleted", submodelId);
            return;
        }
        try {
            var descriptor = registry.findSubmodelDescriptor(submodelId);
            if (descriptor.isEmpty()) {
                index.remove(submodelId);
                return;
            }
            var submodel = fetcher.fetch(descriptor.get());
            if (submodel.isEmpty()) {
                LOG.warn("AID {} changed but cannot be read, keeping its targets", submodelId);
                return;
            }
            var targets = AidTargets.of(submodel.get());
            index.put(submodelId, targets);
            LOG.info("AID {} {}: {} targets", submodelId, event.type().segment(), targets.size());
        } catch (RuntimeException e) {
            LOG.warn("Handling the {} event of {} failed: {}", event.type(), submodelId, e.toString());
        }
    }

    @Override
    public void close() {
        fetchPool.shutdownNow();
    }
}
