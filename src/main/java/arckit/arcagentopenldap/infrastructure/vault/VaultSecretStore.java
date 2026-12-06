// SPDX-FileCopyrightText: 2026 Dédale Solutions
// SPDX-License-Identifier: EUPL-1.2

package arckit.arcagentopenldap.infrastructure.vault;

import arckit.arcagentopenldap.config.CredentialProperties;
import arckit.arcagentopenldap.domain.CredentialDeliveryException;
import arckit.arcagentopenldap.domain.port.SecretStorePort;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Coffre OpenBao / Vault (moteur KV v2) : écrit le secret sous {@code <mount>/<tenant>/<produit>/<compte>}.
 * L'agent n'a besoin que du droit d'écriture ; il ne relit jamais un secret.
 */
@Component
public class VaultSecretStore implements SecretStorePort {

    /** Un segment de chemin ne peut ni contenir de séparateur ni commencer par un point (pas de {@code ..}). */
    private static final Pattern SEGMENT = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}");

    private final CredentialProperties.Vault vault;
    private final ObjectMapper mapper;
    private final HttpClient client;
    private volatile String sessionToken;

    @Autowired
    public VaultSecretStore(CredentialProperties properties, ObjectMapper mapper) {
        this(properties.vault(), mapper, HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(timeout(properties.vault())))
                .build());
    }

    VaultSecretStore(CredentialProperties.Vault vault, ObjectMapper mapper, HttpClient client) {
        this.vault = vault;
        this.mapper = mapper;
        this.client = client;
    }

    @Override
    public void store(String tenant, String product, String account, String password, String orderId) {
        String path = "/v1/" + segment(vault.mount(), "mount") + "/data/"
                + segment(tenant, "tenant") + "/" + segment(product, "produit") + "/" + segment(account, "compte");
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("username", account);
        data.put("password", password);
        if (orderId != null) {
            data.put("orderId", orderId);
        }
        String body = json(Map.of("data", data));

        int status = post(path, body, token());
        if (status == 403 && usesKubernetesAuth()) {
            // Jeton expiré ou révoqué : une seule nouvelle authentification.
            sessionToken = null;
            status = post(path, body, token());
        }
        if (status / 100 != 2) {
            throw new CredentialDeliveryException("Ecriture refusee par le coffre: HTTP " + status
                    + " (compte " + account + ")");
        }
    }

    private String token() {
        if (!usesKubernetesAuth()) {
            if (vault.token() == null || vault.token().isBlank()) {
                throw new CredentialDeliveryException("Jeton du coffre non configure (arc.agent.credentials.vault.token)");
            }
            return vault.token();
        }
        String cached = sessionToken;
        if (cached != null) {
            return cached;
        }
        try {
            String jwt = Files.readString(Path.of(vault.jwtPath())).trim();
            String body = json(Map.of("role", vault.role(), "jwt", jwt));
            HttpResponse<String> response = send(request("/v1/auth/kubernetes/login", body, null));
            if (response.statusCode() / 100 != 2) {
                throw new CredentialDeliveryException("Authentification kubernetes refusee par le coffre: HTTP "
                        + response.statusCode());
            }
            JsonNode token = mapper.readTree(response.body()).path("auth").path("client_token");
            if (token.isMissingNode() || token.asText().isBlank()) {
                throw new CredentialDeliveryException("Reponse d'authentification du coffre sans jeton");
            }
            sessionToken = token.asText();
            return sessionToken;
        } catch (IOException e) {
            throw new CredentialDeliveryException("Authentification kubernetes impossible: " + e.getMessage(), e);
        } catch (JacksonException e) {
            throw new CredentialDeliveryException("Reponse d'authentification du coffre illisible", e);
        }
    }

    private int post(String path, String body, String token) {
        return send(request(path, body, token)).statusCode();
    }

    private HttpRequest request(String path, String body, String token) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(stripTrailingSlash(vault.url()) + path))
                .timeout(Duration.ofSeconds(timeout(vault)))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (token != null) {
            builder.header("X-Vault-Token", token);
        }
        return builder.build();
    }

    private HttpResponse<String> send(HttpRequest request) {
        try {
            return client.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new CredentialDeliveryException("Coffre injoignable: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CredentialDeliveryException("Appel au coffre interrompu", e);
        }
    }

    private boolean usesKubernetesAuth() {
        return "kubernetes".equalsIgnoreCase(vault.authMethod());
    }

    private String json(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JacksonException e) {
            throw new CredentialDeliveryException("Serialisation impossible", e);
        }
    }

    private static String segment(String value, String label) {
        if (value == null || !SEGMENT.matcher(value.trim()).matches()) {
            throw new IllegalArgumentException("Valeur invalide pour le chemin du coffre (" + label + ")");
        }
        return value.trim();
    }

    private static String stripTrailingSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    private static int timeout(CredentialProperties.Vault vault) {
        return vault != null && vault.timeoutSeconds() > 0 ? vault.timeoutSeconds() : 10;
    }
}
