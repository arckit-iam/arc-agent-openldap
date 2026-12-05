// SPDX-FileCopyrightText: 2026 Dédale Solutions
// SPDX-License-Identifier: EUPL-1.2

package arckit.arcagentopenldap.application;

import arckit.arcagentopenldap.domain.model.ArcSyncEvents;
import arckit.arcagentopenldap.domain.model.ArcSyncEvents.AssignmentEvent;
import arckit.arcagentopenldap.domain.model.ArcSyncEvents.ChangedAttribute;
import arckit.arcagentopenldap.domain.model.ArcSyncEvents.EntitlementEvent;
import arckit.arcagentopenldap.domain.model.ArcSyncEvents.IdentityEvent;
import arckit.arcagentopenldap.domain.model.ArcSyncEvents.Reference;
import arckit.arcagentopenldap.domain.model.AttributeChange;
import arckit.arcagentopenldap.domain.model.LdapChange;
import arckit.arcagentopenldap.domain.model.LdapChangeType;

import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Transforme un changement de l'annuaire en événements du modèle commun ARC.
 *
 * <ul>
 *   <li>entrée {@code inetOrgPerson} : événement d'identité ;</li>
 *   <li>entrée {@code groupOfNames} : événement de droit, plus un événement d'affectation par valeur de
 *       {@code member} ajoutée ou retirée ;</li>
 *   <li>les autres classes d'objets sont ignorées.</li>
 * </ul>
 *
 * Les membres techniques déclarés (membre factice d'un groupe, compte de service) ne produisent aucune
 * affectation. Les identifiants d'événements sont déterministes : republier le même changement produit les
 * mêmes identifiants, ce qui permet aux consommateurs d'être idempotents.
 */
public class ArcEventMapper {

    private static final String SOURCE = "ldap";
    private static final String MEMBER = "member";
    private static final DateTimeFormatter ID_TIME =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss.SSS'Z'").withZone(ZoneOffset.UTC);

    private final String system;
    private final String systemId;
    private final Set<String> ignoredMembers;

    /**
     * @param system         identifiant du système cible, par exemple {@code ldap://LDAP01}
     * @param ignoredMembers DN des membres techniques à ignorer, séparés par des points-virgules
     *                       (une virgule fait partie d'un DN) ; peut être vide ou {@code null}
     */
    public ArcEventMapper(String system, String ignoredMembers) {
        this.system = system;
        this.systemId = system.replaceFirst("^[A-Za-z][A-Za-z0-9+.-]*://", "");
        this.ignoredMembers = ignoredMembers == null ? Set.of() : Arrays.stream(ignoredMembers.split(";"))
                .map(ArcEventMapper::normalizeDn)
                .filter(dn -> !dn.isEmpty())
                .collect(Collectors.toSet());
    }

    public ArcSyncEvents.Result map(LdapChange change) {
        List<IdentityEvent> identities = new ArrayList<>();
        List<EntitlementEvent> entitlements = new ArrayList<>();
        List<AssignmentEvent> assignments = new ArrayList<>();

        String eventType = eventType(change.type());
        Set<String> classes = new HashSet<>();
        if (change.objectClasses() != null) {
            change.objectClasses().forEach(c -> classes.add(c.toLowerCase(Locale.ROOT)));
        }

        if (classes.contains("inetorgperson") || classes.contains("person")) {
            identities.add(toIdentity(change, eventType));
        } else if (classes.contains("groupofnames") || classes.contains("groupofuniquenames")) {
            boolean memberOnly = "MODIFIED".equals(eventType) && hasChange(change, MEMBER)
                    && changedAttributes(change, true).isEmpty();
            if (!memberOnly) {
                entitlements.add(toEntitlement(change, eventType));
            }
            assignments.addAll(toAssignments(change, eventType));
        }
        return new ArcSyncEvents.Result(identities, entitlements, assignments);
    }

    // ---- Identité --------------------------------------------------------------------------

    private IdentityEvent toIdentity(LdapChange change, String eventType) {
        String name = firstValue(change, "uid");
        if (name == null) {
            name = rdnValue(change.dn());
        }
        String cn = firstValue(change, "cn");
        return new IdentityEvent(eventId(change), change.timestamp().atOffset(ZoneOffset.UTC), eventType, SOURCE,
                system, 0, name, cn != null ? cn : name, change.entryUuid(), "user", change.origin(),
                changedAttributes(change, false));
    }

    // ---- Droit -----------------------------------------------------------------------------

    private EntitlementEvent toEntitlement(LdapChange change, String eventType) {
        String name = groupName(change);
        return new EntitlementEvent(eventId(change), change.timestamp().atOffset(ZoneOffset.UTC), eventType, SOURCE,
                system, 0, name, name, change.entryUuid(), "group", change.origin(),
                changedAttributes(change, true));
    }

    // ---- Affectation -----------------------------------------------------------------------

    private List<AssignmentEvent> toAssignments(LdapChange change, String eventType) {
        List<String> added = new ArrayList<>();
        List<String> removed = new ArrayList<>();
        if ("CREATED".equals(eventType)) {
            added.addAll(values(change.entry(), MEMBER));
        } else if ("MODIFIED".equals(eventType)) {
            for (AttributeChange attribute : change.changes()) {
                if (!MEMBER.equalsIgnoreCase(attribute.attribute())) {
                    continue;
                }
                List<String> before = orEmpty(attribute.oldValues());
                List<String> after = orEmpty(attribute.newValues());
                Set<String> beforeSet = normalized(before);
                Set<String> afterSet = normalized(after);
                after.stream().filter(v -> !beforeSet.contains(normalizeDn(v))).forEach(added::add);
                before.stream().filter(v -> !afterSet.contains(normalizeDn(v))).forEach(removed::add);
            }
        }

        List<AssignmentEvent> events = new ArrayList<>();
        int index = 0;
        for (String memberDn : added) {
            index = addAssignment(events, change, "ADDED", memberDn, index);
        }
        for (String memberDn : removed) {
            index = addAssignment(events, change, "REMOVED", memberDn, index);
        }
        return events;
    }

    private int addAssignment(List<AssignmentEvent> events, LdapChange change, String type, String memberDn,
                              int index) {
        if (ignoredMembers.contains(normalizeDn(memberDn))) {
            return index;
        }
        String groupName = groupName(change);
        events.add(new AssignmentEvent(
                eventId(change) + "_member_" + type.toLowerCase(Locale.ROOT) + "_" + index,
                change.timestamp().atOffset(ZoneOffset.UTC), type, SOURCE, system, 0,
                new Reference(memberDn, rdnValue(memberDn), null, "user", system),
                new Reference(groupName, groupName, change.entryUuid(), "group", system),
                change.origin(), new ArrayList<>()));
        return index + 1;
    }

    // ---- Utilitaires -----------------------------------------------------------------------

    private String eventId(LdapChange change) {
        return systemId + "_" + change.entryUuid() + "_" + ID_TIME.format(change.timestamp());
    }

    private static String eventType(LdapChangeType type) {
        return switch (type) {
            case ADD -> "CREATED";
            case MODIFY -> "MODIFIED";
            case DELETE -> "DELETED";
            case MODRDN -> "RENAMED";
        };
    }

    private static String groupName(LdapChange change) {
        String cn = firstValue(change, "cn");
        return cn != null ? cn : rdnValue(change.dn());
    }

    private static boolean hasChange(LdapChange change, String attribute) {
        return change.changes().stream().anyMatch(c -> attribute.equalsIgnoreCase(c.attribute()));
    }

    /**
     * Première valeur d'un attribut : état de l'entrée, sinon dernière valeur connue d'après les changements
     * (cas d'une suppression, où l'entrée est absente).
     */
    private static String firstValue(LdapChange change, String attribute) {
        List<String> fromEntry = values(change.entry(), attribute);
        if (!fromEntry.isEmpty()) {
            return fromEntry.get(0);
        }
        for (AttributeChange c : change.changes()) {
            if (attribute.equalsIgnoreCase(c.attribute())) {
                List<String> values = orEmpty(c.newValues()).isEmpty() ? orEmpty(c.oldValues()) : c.newValues();
                if (!values.isEmpty()) {
                    return values.get(0);
                }
            }
        }
        return null;
    }

    private static List<String> values(Map<String, List<String>> entry, String attribute) {
        if (entry == null) {
            return List.of();
        }
        return entry.entrySet().stream()
                .filter(e -> e.getKey().equalsIgnoreCase(attribute) && e.getValue() != null)
                .findFirst()
                .map(Map.Entry::getValue)
                .orElse(List.of());
    }

    /** Changements par attribut ; le renommage ajoute l'ancien et le nouveau DN. */
    private static List<ChangedAttribute> changedAttributes(LdapChange change, boolean excludeMember) {
        List<ChangedAttribute> result = new ArrayList<>();
        if (change.previousDn() != null) {
            result.add(new ChangedAttribute("dn", change.previousDn(), change.dn()));
        }
        for (AttributeChange c : change.changes()) {
            if (excludeMember && MEMBER.equalsIgnoreCase(c.attribute())) {
                continue;
            }
            result.add(new ChangedAttribute(c.attribute(), join(c.oldValues()), join(c.newValues())));
        }
        return result;
    }

    private static String join(List<String> values) {
        return values == null || values.isEmpty() ? null : String.join(", ", values);
    }

    private static List<String> orEmpty(List<String> values) {
        return values == null ? List.of() : values;
    }

    private static Set<String> normalized(List<String> values) {
        Set<String> set = new HashSet<>();
        values.forEach(v -> set.add(normalizeDn(v)));
        return set;
    }

    private static String normalizeDn(String dn) {
        return dn == null ? "" : dn.trim().toLowerCase(Locale.ROOT).replaceAll("\\s*,\\s*", ",");
    }

    /** Valeur du premier RDN d'un DN. Ex : "uid=alice,ou=people,dc=arc" donne "alice". */
    static String rdnValue(String dn) {
        if (dn == null) {
            return null;
        }
        int equals = dn.indexOf('=');
        if (equals < 0) {
            return dn;
        }
        int comma = dn.indexOf(',', equals);
        return (comma < 0 ? dn.substring(equals + 1) : dn.substring(equals + 1, comma)).trim();
    }
}
