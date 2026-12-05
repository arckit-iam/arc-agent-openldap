// SPDX-FileCopyrightText: 2026 Dédale Solutions
// SPDX-License-Identifier: EUPL-1.2

package arckit.arcagentopenldap.domain.model;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * Événements du modèle commun ARC publiés sur {@code arc.sync.identity}, {@code arc.sync.entitlement} et
 * {@code arc.sync.assignment}. Les noms des champs JSON sont ceux du contrat décrit dans la documentation
 * (00, modèle abstrait) : ne pas les renommer sans faire évoluer le contrat.
 */
public final class ArcSyncEvents {

    private ArcSyncEvents() {
    }

    /** Valeur d'un attribut avant et après un changement ; les valeurs multiples sont jointes par une virgule. */
    public record ChangedAttribute(String name, String oldValue, String newValue) {}

    /** Identité ou droit référencé par une affectation. */
    public record Reference(String name, String displayName, String externalId, String type, String system) {}

    public record IdentityEvent(
            String id,
            OffsetDateTime timestamp,
            String eventType,
            String source,
            String system,
            int sourceEventId,
            String name,
            String displayName,
            String externalId,
            String type,
            String origin,
            List<ChangedAttribute> changedAttributes
    ) {}

    public record EntitlementEvent(
            String id,
            OffsetDateTime timestamp,
            String eventType,
            String source,
            String system,
            int sourceEventId,
            String name,
            String displayName,
            String externalId,
            String type,
            String origin,
            List<ChangedAttribute> changedAttributes
    ) {}

    public record AssignmentEvent(
            String id,
            OffsetDateTime timestamp,
            String eventType,
            String source,
            String system,
            int sourceEventId,
            Reference identity,
            Reference entitlement,
            String origin,
            List<ChangedAttribute> changedAttributes
    ) {}

    /** Événements produits à partir d'un changement de l'annuaire. */
    public record Result(List<IdentityEvent> identities,
                         List<EntitlementEvent> entitlements,
                         List<AssignmentEvent> assignments) {

        public boolean isEmpty() {
            return identities.isEmpty() && entitlements.isEmpty() && assignments.isEmpty();
        }
    }
}
