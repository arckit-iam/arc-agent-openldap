// SPDX-FileCopyrightText: 2026 Dédale Solutions
// SPDX-License-Identifier: EUPL-1.2

package arckit.arcagentopenldap.infrastructure.vault;

import arckit.arcagentopenldap.config.CredentialProperties;
import arckit.arcagentopenldap.domain.CredentialDeliveryException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class VaultSecretStoreTest {

    private final ObjectMapper mapper = JsonMapper.builder().build();
    private HttpServer server;
    private final AtomicReference<String> path = new AtomicReference<>();
    private final AtomicReference<String> token = new AtomicReference<>();
    private final AtomicReference<String> body = new AtomicReference<>();
    private final AtomicInteger status = new AtomicInteger(200);

    @BeforeEach
    void startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            path.set(exchange.getRequestURI().getPath());
            token.set(exchange.getRequestHeaders().getFirst("X-Vault-Token"));
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            exchange.sendResponseHeaders(status.get(), -1);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    private VaultSecretStore store() {
        String url = "http://127.0.0.1:" + server.getAddress().getPort();
        return new VaultSecretStore(
                new CredentialProperties.Vault(url, "arc", "token", "s.test", "arc-agent", null, 5),
                mapper, HttpClient.newHttpClient());
    }

    @Test
    void writesTheSecretUnderTenantProductAndAccount() throws Exception {
        store().store("acme", "erp", "svc-erp", "P@ss", "order-1");

        assertThat(path.get()).isEqualTo("/v1/arc/data/acme/erp/svc-erp");
        assertThat(token.get()).isEqualTo("s.test");
        JsonNode data = mapper.readTree(body.get()).path("data");
        assertThat(data.path("username").asText()).isEqualTo("svc-erp");
        assertThat(data.path("password").asText()).isEqualTo("P@ss");
        assertThat(data.path("orderId").asText()).isEqualTo("order-1");
    }

    @Test
    void refusedWriteFailsWithoutLeakingThePassword() {
        status.set(403);

        assertThatThrownBy(() -> store().store("acme", "erp", "svc-erp", "S3cret!", "order-1"))
                .isInstanceOf(CredentialDeliveryException.class)
                .hasMessageContaining("403")
                .hasMessageNotContaining("S3cret!");
    }

    @Test
    void pathTraversalInSegmentsIsRefused() {
        assertThatThrownBy(() -> store().store("..", "erp", "svc", "x", null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store().store("acme", "a/b", "svc", "x", null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store().store("acme", "erp", "svc?x=1", "x", null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(path.get()).isNull();
    }
}
