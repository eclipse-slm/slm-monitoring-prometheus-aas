package org.eclipse.slm.monitoring.prometheus.aas.discovery;

import org.eclipse.digitaltwin.aas4j.v3.model.Submodel;
import org.eclipse.digitaltwin.aas4j.v3.model.SubmodelDescriptor;
import org.eclipse.slm.aas.clients.core.auth.AuthRequestInterceptor;
import org.eclipse.slm.aas.clients.submodelservice.SubmodelEndpoints;
import org.eclipse.slm.aas.core.version.ApiVersion;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Set;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Reads submodels from the endpoint of their descriptor. The service account's token is only sent to the trusted
 * endpoints, so that a descriptor somebody else registered cannot collect it.
 * <p>
 * With {@code onlyTrustedSources} (the default) submodels at other endpoints are not read at all: the Submodel
 * Registry accepts descriptors without authentication, and a descriptor pointing to a forged AID would otherwise make
 * Prometheus scrape any address. Today all AID submodels come from the Resource Management. Sources on the devices
 * (resource-self-description-service) need a rule bound to the address of the resource instead (spec, section 15).
 */
public class SubmodelFetcher {

    private static final Logger LOG = LoggerFactory.getLogger(SubmodelFetcher.class);

    /** A trusted base URL and the base under which it is reached from here (the same if not rewritten). */
    record Trusted(String base, String reachedAt) {
    }

    private final List<Trusted> trusted;
    private final Supplier<Optional<String>> tokens;
    private final boolean onlyTrustedSources;

    /** Endpoints already warned about (bounded, so that a flood of descriptors cannot fill the memory or the log). */
    private final Set<String> warned = ConcurrentHashMap.newKeySet();

    public SubmodelFetcher(List<String> trustedEndpoints, Supplier<Optional<String>> tokens) {
        this(trustedEndpoints, tokens, true);
    }

    public SubmodelFetcher(List<String> trustedEndpoints, Supplier<Optional<String>> tokens,
                           boolean onlyTrustedSources) {
        this.trusted = parse(trustedEndpoints);
        this.tokens = tokens;
        this.onlyTrustedSources = onlyTrustedSources;
    }

    static List<Trusted> parse(List<String> entries) {
        var result = new ArrayList<Trusted>();
        for (var entry : entries) {
            if (entry == null || entry.isBlank()) {
                continue;
            }
            var parts = entry.split("=", 2);
            var base = strip(parts[0].trim());
            var reachedAt = parts.length > 1 && !parts[1].isBlank() ? strip(parts[1].trim()) : base;
            result.add(new Trusted(base, reachedAt));
        }
        return result;
    }

    private static String strip(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    /** The first http(s) endpoint of the descriptor. */
    static Optional<String> href(SubmodelDescriptor descriptor) {
        if (descriptor.getEndpoints() == null) {
            return Optional.empty();
        }
        return descriptor.getEndpoints().stream()
                .filter(e -> e.getProtocolInformation() != null && e.getProtocolInformation().getHref() != null)
                .map(e -> e.getProtocolInformation().getHref())
                .filter(h -> h.startsWith("http://") || h.startsWith("https://"))
                .findFirst();
    }

    /** Scheme, host and port of a URL, for the log (no paths of foreign descriptors). */
    private static String origin(String href) {
        try {
            var uri = java.net.URI.create(href);
            return uri.getScheme() + "://" + uri.getHost() + (uri.getPort() >= 0 ? ":" + uri.getPort() : "");
        } catch (IllegalArgumentException e) {
            return "<invalid URL>";
        }
    }

    /** The URL to read and whether it gets the token. */
    record Resolved(String url, boolean trusted) {
    }

    Resolved resolve(String href) {
        for (var t : trusted) {
            if (href.equals(t.base()) || href.startsWith(t.base() + "/")) {
                return new Resolved(t.reachedAt() + href.substring(t.base().length()), true);
            }
        }
        return new Resolved(href, false);
    }

    /** The submodel, empty if it cannot be read (not found, no access, unreachable). */
    public Optional<Submodel> fetch(SubmodelDescriptor descriptor) {
        var href = href(descriptor);
        if (href.isEmpty()) {
            return Optional.empty();
        }
        var resolved = resolve(href.get());
        if (!resolved.trusted() && onlyTrustedSources) {
            var origin = origin(href.get());
            if (warned.size() < 1000 && warned.add(origin)) {
                LOG.warn("Ignoring AID submodel {} at {}: not a trusted endpoint "
                        + "(slm.monitoring.discovery.trusted-endpoints)", descriptor.getId(), origin);
            }
            return Optional.empty();
        }
        AuthRequestInterceptor auth = null;
        if (resolved.trusted()) {
            var token = tokens.get();
            if (token.isPresent()) {
                var value = "Bearer " + token.get();
                auth = new AuthRequestInterceptor() {
                    @Override
                    public String getAuthorizationHeaderValue() {
                        return value;
                    }
                };
            }
        }
        try {
            return Optional.ofNullable(SubmodelEndpoints.forUrl(resolved.url(), ApiVersion.V3_0, auth).getSubmodel());
        } catch (RuntimeException e) {
            LOG.debug("Cannot read submodel {} from {}: {}", descriptor.getId(), resolved.url(), e.toString());
            return Optional.empty();
        }
    }
}
