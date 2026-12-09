package org.eclipse.slm.monitoring.prometheus.aas.discovery;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.http.MediaType;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Access tokens of the service account of prometheus-aas (Keycloak client credentials), cached until shortly before
 * they expire. Without a client secret there is no token.
 */
public class ClientCredentialsTokens implements Supplier<Optional<String>> {

    private static final Logger LOG = LoggerFactory.getLogger(ClientCredentialsTokens.class);

    /**
     * {@code slm.monitoring.keycloak.*}.
     *
     * @param tokenUrl     e.g. {@code http://keycloak:8080/auth/realms/fabos/protocol/openid-connect/token}
     * @param clientId     the client, {@code prometheus-aas}
     * @param clientSecret its secret
     * @param insecure     accept any TLS certificate of Keycloak (the SLM services use its external URL, whose
     *                     certificate is often self-signed; the issuer of the token must be that URL)
     */
    @ConfigurationProperties("slm.monitoring.keycloak")
    public record Settings(String tokenUrl, String clientId, String clientSecret, boolean insecure) {
        @Override
        public String toString() {
            return "Settings[tokenUrl=" + tokenUrl + ", clientId=" + clientId + ", insecure=" + insecure + "]";
        }
    }

    private final Settings settings;
    private final RestClient http;
    private final Clock clock;
    private String token;
    private Instant expiresAt = Instant.EPOCH;

    public ClientCredentialsTokens(Settings settings, RestClient.Builder http, Clock clock) {
        this.settings = settings;
        if (settings.insecure()) {
            http = http.requestFactory(new org.springframework.http.client.JdkClientHttpRequestFactory(
                    java.net.http.HttpClient.newBuilder().sslContext(trustAll()).build()));
        }
        this.http = http.build();
        this.clock = clock;
    }

    private static javax.net.ssl.SSLContext trustAll() {
        try {
            var context = javax.net.ssl.SSLContext.getInstance("TLS");
            context.init(null, new javax.net.ssl.TrustManager[]{new javax.net.ssl.X509TrustManager() {
                @Override
                public void checkClientTrusted(java.security.cert.X509Certificate[] chain, String authType) {
                }

                @Override
                public void checkServerTrusted(java.security.cert.X509Certificate[] chain, String authType) {
                }

                @Override
                public java.security.cert.X509Certificate[] getAcceptedIssuers() {
                    return new java.security.cert.X509Certificate[0];
                }
            }}, new java.security.SecureRandom());
            return context;
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public synchronized Optional<String> get() {
        if (settings.clientSecret() == null || settings.clientSecret().isBlank() || settings.tokenUrl() == null) {
            return Optional.empty();
        }
        if (token != null && clock.instant().isBefore(expiresAt)) {
            return Optional.of(token);
        }
        try {
            var form = new LinkedMultiValueMap<String, String>();
            form.add("grant_type", "client_credentials");
            form.add("client_id", settings.clientId());
            form.add("client_secret", settings.clientSecret());
            @SuppressWarnings("unchecked")
            Map<String, Object> response = http.post().uri(settings.tokenUrl())
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED).body(form)
                    .retrieve().body(Map.class);
            if (response == null || !(response.get("access_token") instanceof String t)) {
                LOG.warn("Keycloak returned no access token for client {}", settings.clientId());
                return Optional.empty();
            }
            var expiresIn = response.get("expires_in") instanceof Number n ? n.longValue() : 60;
            token = t;
            expiresAt = clock.instant().plusSeconds(Math.max(5, expiresIn - 30));
            return Optional.of(token);
        } catch (RuntimeException e) {
            LOG.warn("Cannot get a token for client {} from {}: {}", settings.clientId(), settings.tokenUrl(), e.toString());
            return Optional.empty();
        }
    }
}
