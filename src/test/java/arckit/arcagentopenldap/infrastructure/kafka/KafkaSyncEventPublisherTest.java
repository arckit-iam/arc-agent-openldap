// SPDX-FileCopyrightText: 2026 Dédale Solutions
// SPDX-License-Identifier: EUPL-1.2

package arckit.arcagentopenldap.infrastructure.kafka;

import arckit.arcagentopenldap.application.ArcEventMapper;
import arckit.arcagentopenldap.domain.model.LdapChange;
import arckit.arcagentopenldap.domain.model.LdapChangeType;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class KafkaSyncEventPublisherTest {

    private static final String SYSTEM = "ldap://LDAP01";
    private static final String ALICE = "uid=alice,ou=people,dc=arc,dc=local";
    private static final Instant T = Instant.parse("2026-11-22T12:00:00Z");

    @SuppressWarnings("unchecked")
    private final KafkaTemplate<String, String> template = mock(KafkaTemplate.class);
    private final ObjectMapper objectMapper = JsonMapper.builder().build();
    private final KafkaSyncEventPublisher publisher = new KafkaSyncEventPublisher(template, objectMapper,
            new ArcEventMapper(SYSTEM, ""), "arc.sync.identity", "arc.sync.entitlement", "arc.sync.assignment");

    @SuppressWarnings("unchecked")
    private void acknowledgeSends() {
        SendResult<String, String> ack = mock(SendResult.class);
        when(template.send(anyString(), anyString(), anyString())).thenReturn(CompletableFuture.completedFuture(ack));
    }

    @Test
    void identityChange_isPublishedOnIdentityTopic_withDisplayNameAsKey() throws Exception {
        acknowledgeSends();
        LdapChange change = new LdapChange(LdapChangeType.ADD, ALICE, null, "uuid-1",
                List.of("top", "inetOrgPerson"), T, null, "external", List.of(),
                Map.of("uid", List.of("alice"), "cn", List.of("Alice Martin")));

        publisher.publish(change);

        org.mockito.ArgumentCaptor<String> json = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(template).send(eq("arc.sync.identity"), eq("Alice Martin"), json.capture());
        JsonNode node = objectMapper.readTree(json.getValue());
        assertThat(node.path("eventType").asString()).isEqualTo("CREATED");
        assertThat(node.path("name").asString()).isEqualTo("alice");
        assertThat(node.path("timestamp").asString()).isEqualTo("2026-11-22T12:00:00Z");
        assertThat(node.path("system").asString()).isEqualTo(SYSTEM);
        assertThat(node.path("source").asString()).isEqualTo("ldap");
        assertThat(node.path("origin").asString()).isEqualTo("external");
        assertThat(node.path("sourceEventId").asInt()).isZero();
    }

    @Test
    void groupChange_isPublishedOnEntitlementAndAssignmentTopics() throws Exception {
        acknowledgeSends();
        LdapChange change = new LdapChange(LdapChangeType.ADD, "cn=admins,ou=groups,dc=arc,dc=local", null,
                "uuid-2", List.of("top", "groupOfNames"), T, null, "arc-agent", List.of(),
                Map.of("cn", List.of("admins"), "member", List.of(ALICE)));

        publisher.publish(change);

        verify(template).send(eq("arc.sync.entitlement"), eq("admins"), anyString());
        org.mockito.ArgumentCaptor<String> json = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(template).send(eq("arc.sync.assignment"), eq("alice_admins"), json.capture());
        JsonNode node = objectMapper.readTree(json.getValue());
        assertThat(node.path("identity").path("name").asString()).isEqualTo(ALICE);
        assertThat(node.path("entitlement").path("name").asString()).isEqualTo("admins");
    }

    @Test
    void ignoredObject_publishesNothing() {
        LdapChange change = new LdapChange(LdapChangeType.ADD, "ou=people,dc=arc,dc=local", null, "uuid-3",
                List.of("top", "organizationalUnit"), T, null, "external", List.of(), Map.of());

        publisher.publish(change);

        verify(template, never()).send(anyString(), anyString(), anyString());
    }

    @Test
    void sendFailure_isReportedSoTheChangeIsReplayed() {
        when(template.send(anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("broker indisponible")));
        LdapChange change = new LdapChange(LdapChangeType.ADD, ALICE, null, "uuid-1",
                List.of("inetOrgPerson"), T, null, "external", List.of(), Map.of("uid", List.of("alice")));

        assertThatThrownBy(() -> publisher.publish(change))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("publication Kafka impossible");
    }

    @Test
    void assignmentKey_fallsBackWhenNamesAreMissing() {
        var identityOnly = new arckit.arcagentopenldap.domain.model.ArcSyncEvents.AssignmentEvent(
                "id", null, "ADDED", "ldap", SYSTEM, 0,
                new arckit.arcagentopenldap.domain.model.ArcSyncEvents.Reference("n", null, null, "user", SYSTEM),
                new arckit.arcagentopenldap.domain.model.ArcSyncEvents.Reference(null, null, null, "group", SYSTEM),
                null, List.of());

        assertThat(KafkaSyncEventPublisher.assignmentKey(identityOnly)).isEqualTo("n");
    }
}
