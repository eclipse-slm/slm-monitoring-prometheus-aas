package org.eclipse.slm.monitoring.prometheus.aas.discovery;

import org.eclipse.digitaltwin.aas4j.v3.model.Submodel;
import org.eclipse.slm.aas.submodeltemplates.aid.AidInterface;
import org.eclipse.slm.aas.submodeltemplates.aid.AidReader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Maps the Asset Interfaces Description of a resource to scrape targets. */
public final class AidTargets {

    private static final Logger LOG = LoggerFactory.getLogger(AidTargets.class);

    public static final String ID_PREFIX = "AssetInterfacesDescription-";
    public static final String PURPOSE_PROMETHEUS_METRICS = "https://eclipse.dev/slm/aas/purposes/prometheus-metrics";
    static final String HTTP_BINDING = org.eclipse.slm.aas.submodeltemplates.aid.AidSemantics.PROTOCOL_HTTP;
    /** Type of the qualifier that tells where an interface comes from (slm-common: {@code ProvidedServicesAid}). */
    static final String SOURCE_QUALIFIER_TYPE = "SLM/Source";
    /** Only interfaces that a capability reports are scraped; interfaces entered at the resource (e.g. {@code resource-api}) are not. */
    static final String CAPABILITY_SOURCE_PREFIX = "capability:";
    static final String DEFAULT_METRICS_PATH = "/metrics";

    private AidTargets() {
    }

    /** The resource id of an AID submodel id {@code AssetInterfacesDescription-<uuid>}; empty for other ids. */
    public static Optional<String> resourceId(String submodelId) {
        if (submodelId == null || !submodelId.startsWith(ID_PREFIX)) {
            return Optional.empty();
        }
        try {
            var rest = submodelId.substring(ID_PREFIX.length());
            var uuid = UUID.fromString(rest);
            return uuid.toString().equalsIgnoreCase(rest) ? Optional.of(uuid.toString()) : Optional.empty();
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /**
     * The targets of the interfaces with purpose {@code prometheus-metrics}, HTTP binding, an http(s) base and no
     * security other than {@code nosec}, that a capability reported (source {@code capability:*}). Other interfaces are
     * skipped: defense in depth, so that an interface entered at a resource never makes the monitoring request an address.
     */
    public static List<ScrapeTarget> of(Submodel submodel) {
        var resourceId = resourceId(submodel.getId());
        if (resourceId.isEmpty() || !AidReader.isAidSubmodel(submodel)) {
            return List.of();
        }
        var result = new ArrayList<ScrapeTarget>();
        for (var itf : AidReader.read(submodel).interfaces()) {
            target(resourceId.get(), itf).ifPresent(result::add);
        }
        return result;
    }

    private static Optional<ScrapeTarget> target(String resourceId, AidInterface itf) {
        if (!itf.hasSupplementalSemanticId(PURPOSE_PROMETHEUS_METRICS)) {
            return Optional.empty();
        }
        var source = itf.qualifierValue(SOURCE_QUALIFIER_TYPE).orElse("");
        if (!source.startsWith(CAPABILITY_SOURCE_PREFIX)) {
            LOG.warn("Skipping interface {} of resource {}: source '{}' is not a capability", itf.idShort(), resourceId, source);
            return Optional.empty();
        }
        if (!itf.hasSupplementalSemanticId(HTTP_BINDING)) {
            LOG.debug("Skipping interface {} of resource {}: no HTTP binding", itf.idShort(), resourceId);
            return Optional.empty();
        }
        if (!itf.securitySchemes().isEmpty() && !itf.securitySchemes().equals(List.of("nosec_sc"))) {
            LOG.info("Skipping interface {} of resource {}: security {} is not supported", itf.idShort(), resourceId,
                    itf.securitySchemes());
            return Optional.empty();
        }
        var base = itf.baseUri().orElse(null);
        if (base == null || base.getHost() == null || base.getPort() < 1
                || !("http".equals(base.getScheme()) || "https".equals(base.getScheme()))) {
            return Optional.empty();
        }
        var host = base.getHost().contains(":") && !base.getHost().startsWith("[") ? "[" + base.getHost() + "]" : base.getHost();
        var path = itf.hrefs().stream().filter(h -> h.startsWith("/")).findFirst().orElse(DEFAULT_METRICS_PATH);
        var service = itf.title() != null && !itf.title().isBlank() ? itf.title() : itf.idShort();
        return Optional.of(new ScrapeTarget(resourceId, base.getScheme(), host + ":" + base.getPort(), path, service));
    }
}
