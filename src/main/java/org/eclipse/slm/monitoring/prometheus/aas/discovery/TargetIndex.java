package org.eclipse.slm.monitoring.prometheus.aas.discovery;

import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/** The scrape targets, per AID submodel id. Listeners get the ids of the resources with targets after each change. */
@Component
public class TargetIndex {

    private final Map<String, List<ScrapeTarget>> bySubmodel = new ConcurrentHashMap<>();
    private final List<Consumer<Set<String>>> listeners = new CopyOnWriteArrayList<>();

    public synchronized void replaceAll(Map<String, List<ScrapeTarget>> targets) {
        bySubmodel.clear();
        targets.forEach((id, list) -> {
            if (!list.isEmpty()) {
                bySubmodel.put(id, List.copyOf(list));
            }
        });
        changed();
    }

    public synchronized void put(String submodelId, List<ScrapeTarget> targets) {
        if (targets.isEmpty()) {
            bySubmodel.remove(submodelId);
        } else {
            bySubmodel.put(submodelId, List.copyOf(targets));
        }
        changed();
    }

    public synchronized void remove(String submodelId) {
        if (bySubmodel.remove(submodelId) != null) {
            changed();
        }
    }

    public List<ScrapeTarget> all() {
        return bySubmodel.values().stream().flatMap(List::stream).toList();
    }

    public Set<String> resourceIds() {
        return bySubmodel.values().stream().flatMap(List::stream).map(ScrapeTarget::resourceId).collect(Collectors.toSet());
    }

    public void addListener(Consumer<Set<String>> listener) {
        listeners.add(listener);
    }

    private void changed() {
        var ids = resourceIds();
        listeners.forEach(l -> l.accept(ids));
    }
}
