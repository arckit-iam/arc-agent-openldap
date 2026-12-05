// SPDX-FileCopyrightText: 2026 Dédale Solutions
// SPDX-License-Identifier: EUPL-1.2

package arckit.arcagentopenldap.infrastructure.kafka;

import arckit.arcagentopenldap.application.ArcEventMapper;
import arckit.arcagentopenldap.domain.model.ArcSyncEvents;
import arckit.arcagentopenldap.domain.model.LdapChange;
import arckit.arcagentopenldap.domain.port.SyncEventPublisherPort;
import org.springframework.kafka.core.KafkaTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.util.concurrent.TimeUnit;

/**
 * Publie les événements ARC sur les topics {@code arc.sync.identity}, {@code arc.sync.entitlement} et
 * {@code arc.sync.assignment}. Les clés de message sont celles que les autres producteurs du contrat
 * utilisent (nom lisible de l'identité, nom du droit, couple identité et droit pour une affectation) : les
 * événements d'un même objet restent ordonnés dans une partition.
 */
public class KafkaSyncEventPublisher implements SyncEventPublisherPort {

    private static final long SEND_TIMEOUT_SECONDS = 10;

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper objectMapper;
    private final ArcEventMapper mapper;
    private final String identityTopic;
    private final String entitlementTopic;
    private final String assignmentTopic;

    public KafkaSyncEventPublisher(KafkaTemplate<String, String> kafkaTemplate, ObjectMapper objectMapper,
                                   ArcEventMapper mapper, String identityTopic, String entitlementTopic,
                                   String assignmentTopic) {
        this.kafkaTemplate = kafkaTemplate;
        this.objectMapper = objectMapper;
        this.mapper = mapper;
        this.identityTopic = identityTopic;
        this.entitlementTopic = entitlementTopic;
        this.assignmentTopic = assignmentTopic;
    }

    @Override
    public void publish(LdapChange change) {
        ArcSyncEvents.Result result = mapper.map(change);
        try {
            for (ArcSyncEvents.IdentityEvent event : result.identities()) {
                send(identityTopic, event.displayName(), event);
            }
            for (ArcSyncEvents.EntitlementEvent event : result.entitlements()) {
                send(entitlementTopic, event.name(), event);
            }
            for (ArcSyncEvents.AssignmentEvent event : result.assignments()) {
                send(assignmentTopic, assignmentKey(event), event);
            }
        } catch (JacksonException e) {
            throw new IllegalStateException("serialisation impossible: dn=" + change.dn(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("publication interrompue: dn=" + change.dn(), e);
        } catch (Exception e) {
            throw new IllegalStateException("publication Kafka impossible: dn=" + change.dn(), e);
        }
    }

    private void send(String topic, String key, Object event) throws Exception {
        kafkaTemplate.send(topic, key, objectMapper.writeValueAsString(event))
                .get(SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    static String assignmentKey(ArcSyncEvents.AssignmentEvent event) {
        String identity = event.identity().displayName() != null
                ? event.identity().displayName() : event.identity().name();
        String entitlement = event.entitlement().name();
        return identity != null && entitlement != null ? identity + "_" + entitlement
                : (identity != null ? identity : entitlement);
    }
}
