// SPDX-FileCopyrightText: 2026 Dédale Solutions
// SPDX-License-Identifier: EUPL-1.2

package arckit.arcagentopenldap.config;

import tools.jackson.databind.ObjectMapper;
import arckit.arcagentopenldap.application.LdapCollectionService;
import arckit.arcagentopenldap.domain.port.CursorStorePort;
import arckit.arcagentopenldap.domain.port.LdapChangeSourcePort;
import arckit.arcagentopenldap.domain.port.OwnWriteRegistryPort;
import arckit.arcagentopenldap.application.ArcEventMapper;
import arckit.arcagentopenldap.domain.port.SyncEventPublisherPort;
import arckit.arcagentopenldap.infrastructure.kafka.KafkaCursorStore;
import arckit.arcagentopenldap.infrastructure.kafka.KafkaSyncEventPublisher;
import arckit.arcagentopenldap.infrastructure.ldap.PersistentSearchChangeSource;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaTemplate;

/** Assemblage du module de collecte ; actif uniquement si {@code arc.agent.collection.enabled=true}. */
@Configuration
@ConditionalOnProperty(prefix = "arc.agent.collection", name = "enabled", havingValue = "true")
public class CollectionConfig {

    @Bean
    public LdapChangeSourcePort ldapChangeSource(AgentProperties properties, CollectionProperties collection) {
        return new PersistentSearchChangeSource(properties.ldap(), collection.filter(),
                collection.timeout().toMillis());
    }

    @Bean
    public SyncEventPublisherPort syncEventPublisher(KafkaTemplate<String, String> kafkaTemplate,
                                                     ObjectMapper objectMapper, AgentProperties properties,
                                                     CollectionProperties collection) {
        ArcEventMapper mapper = new ArcEventMapper(properties.targetSystem(), collection.ignoredMembers());
        return new KafkaSyncEventPublisher(kafkaTemplate, objectMapper, mapper, collection.identityTopic(),
                collection.entitlementTopic(), collection.assignmentTopic());
    }

    @Bean
    public CursorStorePort cursorStore(KafkaProperties kafkaProperties, KafkaTemplate<String, String> kafkaTemplate,
                                       CollectionProperties collection) {
        return new KafkaCursorStore(kafkaProperties.buildConsumerProperties(), kafkaTemplate,
                collection.cursorTopic());
    }

    @Bean(initMethod = "start", destroyMethod = "stop")
    public LdapCollectionService ldapCollectionService(LdapChangeSourcePort source,
                                                       SyncEventPublisherPort publisher,
                                                       CursorStorePort cursorStore,
                                                       OwnWriteRegistryPort ownWrites,
                                                       AgentProperties properties,
                                                       CollectionProperties collection) {
        return new LdapCollectionService(source, publisher, cursorStore, ownWrites,
                properties.targetSystem(), collection.retryDelay());
    }
}
