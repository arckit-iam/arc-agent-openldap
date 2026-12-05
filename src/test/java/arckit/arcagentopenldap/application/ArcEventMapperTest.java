// SPDX-FileCopyrightText: 2026 Dédale Solutions
// SPDX-License-Identifier: EUPL-1.2

package arckit.arcagentopenldap.application;

import arckit.arcagentopenldap.domain.model.ArcSyncEvents.AssignmentEvent;
import arckit.arcagentopenldap.domain.model.ArcSyncEvents.EntitlementEvent;
import arckit.arcagentopenldap.domain.model.ArcSyncEvents.IdentityEvent;
import arckit.arcagentopenldap.domain.model.ArcSyncEvents.Result;
import arckit.arcagentopenldap.domain.model.AttributeChange;
import arckit.arcagentopenldap.domain.model.LdapChange;
import arckit.arcagentopenldap.domain.model.LdapChangeType;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ArcEventMapperTest {

    private static final String SYSTEM = "ldap://LDAP01";
    private static final String ALICE = "uid=alice,ou=people,dc=arc,dc=local";
    private static final String BOB = "uid=bob,ou=people,dc=arc,dc=local";
    private static final String ADMIN = "uid=admin,ou=system";
    private static final String GROUP_DN = "cn=admins,ou=groups,dc=arc,dc=local";
    private static final List<String> PERSON = List.of("top", "person", "inetOrgPerson");
    private static final List<String> GROUP = List.of("top", "groupOfNames");
    private static final Instant T = Instant.parse("2026-11-22T12:00:00Z");

    private final ArcEventMapper mapper = new ArcEventMapper(SYSTEM, ADMIN);

    private static LdapChange change(LdapChangeType type, String dn, String previousDn, List<String> classes,
                                     String origin, List<AttributeChange> changes, Map<String, List<String>> entry) {
        return new LdapChange(type, dn, previousDn, "uuid-1", classes, T, null, origin, changes, entry);
    }

    @Test
    void addPerson_producesCreatedIdentity() {
        Result result = mapper.map(change(LdapChangeType.ADD, ALICE, null, PERSON, "external", List.of(),
                Map.of("uid", List.of("alice"), "cn", List.of("Alice Martin"), "mail", List.of("alice@corp"))));

        assertThat(result.entitlements()).isEmpty();
        assertThat(result.assignments()).isEmpty();
        assertThat(result.identities()).hasSize(1);
        IdentityEvent event = result.identities().get(0);
        assertThat(event.eventType()).isEqualTo("CREATED");
        assertThat(event.name()).isEqualTo("alice");
        assertThat(event.displayName()).isEqualTo("Alice Martin");
        assertThat(event.externalId()).isEqualTo("uuid-1");
        assertThat(event.type()).isEqualTo("user");
        assertThat(event.source()).isEqualTo("ldap");
        assertThat(event.system()).isEqualTo(SYSTEM);
        assertThat(event.origin()).isEqualTo("external");
        assertThat(event.id()).isEqualTo("LDAP01_uuid-1_20261122T120000.000Z");
        assertThat(event.timestamp().toInstant()).isEqualTo(T);
    }

    @Test
    void sameChange_producesSameIds() {
        LdapChange change = change(LdapChangeType.ADD, ALICE, null, PERSON, "external", List.of(),
                Map.of("uid", List.of("alice")));

        assertThat(mapper.map(change).identities().get(0).id())
                .isEqualTo(mapper.map(change).identities().get(0).id());
    }

    @Test
    void modifyPerson_carriesChangedAttributes() {
        Result result = mapper.map(change(LdapChangeType.MODIFY, ALICE, null, PERSON, "arc-agent",
                List.of(new AttributeChange("mail", "replace", List.of("a@corp"), List.of("a@live"))),
                Map.of("uid", List.of("alice"), "cn", List.of("Alice Martin"), "mail", List.of("a@live"))));

        IdentityEvent event = result.identities().get(0);
        assertThat(event.eventType()).isEqualTo("MODIFIED");
        assertThat(event.origin()).isEqualTo("arc-agent");
        assertThat(event.changedAttributes()).hasSize(1);
        assertThat(event.changedAttributes().get(0).name()).isEqualTo("mail");
        assertThat(event.changedAttributes().get(0).oldValue()).isEqualTo("a@corp");
        assertThat(event.changedAttributes().get(0).newValue()).isEqualTo("a@live");
    }

    @Test
    void multipleValues_areJoined() {
        Result result = mapper.map(change(LdapChangeType.MODIFY, ALICE, null, PERSON, "external",
                List.of(new AttributeChange("mail", "add", null, List.of("a@corp", "a@live"))),
                Map.of("uid", List.of("alice"))));

        assertThat(result.identities().get(0).changedAttributes().get(0).oldValue()).isNull();
        assertThat(result.identities().get(0).changedAttributes().get(0).newValue()).isEqualTo("a@corp, a@live");
    }

    @Test
    void deletePerson_withoutEntry_usesLastKnownAttributes() {
        Result result = mapper.map(change(LdapChangeType.DELETE, ALICE, null, PERSON, "external",
                List.of(new AttributeChange("uid", "delete", List.of("alice"), null),
                        new AttributeChange("cn", "delete", List.of("Alice Martin"), null)),
                null));

        IdentityEvent event = result.identities().get(0);
        assertThat(event.eventType()).isEqualTo("DELETED");
        assertThat(event.name()).isEqualTo("alice");
        assertThat(event.displayName()).isEqualTo("Alice Martin");
    }

    @Test
    void personWithoutUid_usesRdnOfDn() {
        Result result = mapper.map(change(LdapChangeType.ADD, "cn=Carol,ou=people,dc=arc,dc=local", null,
                PERSON, "external", List.of(), Map.of()));

        assertThat(result.identities().get(0).name()).isEqualTo("Carol");
        assertThat(result.identities().get(0).displayName()).isEqualTo("Carol");
    }

    @Test
    void modrdnPerson_isRenamedWithPreviousDn() {
        Result result = mapper.map(change(LdapChangeType.MODRDN, "uid=alice2,ou=people,dc=arc,dc=local", ALICE,
                PERSON, "external", List.of(), Map.of("uid", List.of("alice2"), "cn", List.of("Alice Martin"))));

        IdentityEvent event = result.identities().get(0);
        assertThat(event.eventType()).isEqualTo("RENAMED");
        assertThat(event.changedAttributes()).hasSize(1);
        assertThat(event.changedAttributes().get(0).name()).isEqualTo("dn");
        assertThat(event.changedAttributes().get(0).oldValue()).isEqualTo(ALICE);
    }

    @Test
    void addGroup_producesEntitlementAndOneAssignmentPerMember_ignoringTechnicalMember() {
        Result result = mapper.map(change(LdapChangeType.ADD, GROUP_DN, null, GROUP, "arc-agent", List.of(),
                Map.of("cn", List.of("admins"), "member", List.of(ADMIN, ALICE))));

        assertThat(result.identities()).isEmpty();
        assertThat(result.entitlements()).hasSize(1);
        EntitlementEvent group = result.entitlements().get(0);
        assertThat(group.eventType()).isEqualTo("CREATED");
        assertThat(group.name()).isEqualTo("admins");
        assertThat(group.type()).isEqualTo("group");
        assertThat(group.externalId()).isEqualTo("uuid-1");
        assertThat(result.assignments()).hasSize(1);
        AssignmentEvent assignment = result.assignments().get(0);
        assertThat(assignment.eventType()).isEqualTo("ADDED");
        assertThat(assignment.identity().name()).isEqualTo(ALICE);
        assertThat(assignment.identity().displayName()).isEqualTo("alice");
        assertThat(assignment.identity().system()).isEqualTo(SYSTEM);
        assertThat(assignment.entitlement().name()).isEqualTo("admins");
        assertThat(assignment.entitlement().externalId()).isEqualTo("uuid-1");
        assertThat(assignment.origin()).isEqualTo("arc-agent");
    }

    @Test
    void modifyMember_producesAddedAndRemovedAssignments_withoutEntitlementEvent() {
        Result result = mapper.map(change(LdapChangeType.MODIFY, GROUP_DN, null, GROUP, "external",
                List.of(new AttributeChange("member", "replace", List.of(ADMIN, ALICE), List.of(ADMIN, BOB))),
                Map.of("cn", List.of("admins"), "member", List.of(ADMIN, BOB))));

        assertThat(result.entitlements()).isEmpty();
        assertThat(result.assignments()).extracting(AssignmentEvent::eventType).containsExactly("ADDED", "REMOVED");
        assertThat(result.assignments().get(0).identity().name()).isEqualTo(BOB);
        assertThat(result.assignments().get(1).identity().name()).isEqualTo(ALICE);
        assertThat(result.assignments()).extracting(AssignmentEvent::id).doesNotHaveDuplicates();
    }

    @Test
    void modifyGroup_otherAttribute_producesModifiedEntitlement() {
        Result result = mapper.map(change(LdapChangeType.MODIFY, GROUP_DN, null, GROUP, "external",
                List.of(new AttributeChange("description", "add", null, List.of("equipe"))),
                Map.of("cn", List.of("admins"), "description", List.of("equipe"))));

        assertThat(result.entitlements()).hasSize(1);
        assertThat(result.entitlements().get(0).eventType()).isEqualTo("MODIFIED");
        assertThat(result.assignments()).isEmpty();
    }

    @Test
    void memberComparison_ignoresCaseAndSpaces() {
        Result result = mapper.map(change(LdapChangeType.MODIFY, GROUP_DN, null, GROUP, "external",
                List.of(new AttributeChange("member", "replace",
                        List.of("UID=alice, ou=people, dc=arc, dc=local"), List.of(ALICE))),
                Map.of("cn", List.of("admins"))));

        assertThat(result.isEmpty()).isTrue();
    }

    @Test
    void deleteGroup_producesDeletedEntitlementOnly() {
        Result result = mapper.map(change(LdapChangeType.DELETE, GROUP_DN, null, GROUP, "external",
                List.of(new AttributeChange("cn", "delete", List.of("admins"), null),
                        new AttributeChange("member", "delete", List.of(ALICE), null)),
                null));

        assertThat(result.entitlements()).hasSize(1);
        assertThat(result.entitlements().get(0).eventType()).isEqualTo("DELETED");
        assertThat(result.entitlements().get(0).name()).isEqualTo("admins");
        assertThat(result.assignments()).isEmpty();
    }

    @Test
    void groupWithoutCn_usesRdnOfDn() {
        Result result = mapper.map(change(LdapChangeType.ADD, GROUP_DN, null, GROUP, "external", List.of(),
                Map.of("member", List.of(ALICE))));

        assertThat(result.entitlements().get(0).name()).isEqualTo("admins");
        assertThat(result.assignments().get(0).entitlement().name()).isEqualTo("admins");
    }

    @Test
    void otherObjectClass_isIgnored() {
        Result result = mapper.map(change(LdapChangeType.ADD, "ou=people,dc=arc,dc=local", null,
                List.of("top", "organizationalUnit"), "external", List.of(), Map.of("ou", List.of("people"))));

        assertThat(result.isEmpty()).isTrue();
    }

    @Test
    void missingObjectClasses_isIgnored() {
        Result result = mapper.map(change(LdapChangeType.ADD, ALICE, null, null, "external", List.of(), Map.of()));

        assertThat(result.isEmpty()).isTrue();
    }

    @Test
    void noIgnoredMembers_keepsEveryMember() {
        ArcEventMapper open = new ArcEventMapper(SYSTEM, null);

        Result result = open.map(change(LdapChangeType.ADD, GROUP_DN, null, GROUP, "external", List.of(),
                Map.of("cn", List.of("admins"), "member", List.of(ADMIN, ALICE))));

        assertThat(result.assignments()).hasSize(2);
    }

    @Test
    void ignoredMembers_acceptSeveralDnSeparatedBySemicolons() {
        ArcEventMapper two = new ArcEventMapper(SYSTEM, ADMIN + ";" + BOB + ";");

        Result result = two.map(change(LdapChangeType.ADD, GROUP_DN, null, GROUP, "external", List.of(),
                Map.of("cn", List.of("admins"), "member", List.of(ADMIN, BOB, ALICE))));

        assertThat(result.assignments()).hasSize(1);
        assertThat(result.assignments().get(0).identity().name()).isEqualTo(ALICE);
    }

    @Test
    void rdnValue_handlesDnWithoutEquals() {
        assertThat(ArcEventMapper.rdnValue("alice")).isEqualTo("alice");
        assertThat(ArcEventMapper.rdnValue(null)).isNull();
        assertThat(ArcEventMapper.rdnValue("cn=solo")).isEqualTo("solo");
    }
}
