// SPDX-FileCopyrightText: 2026 Dédale Solutions
// SPDX-License-Identifier: EUPL-1.2

package arckit.arcagentopenldap.infrastructure.ldap;

import arckit.arcagentopenldap.application.CredentialService;
import arckit.arcagentopenldap.config.AgentProperties;
import arckit.arcagentopenldap.config.CredentialProperties;
import arckit.arcagentopenldap.domain.ProvisioningCommand;
import arckit.arcagentopenldap.domain.port.CredentialMailerPort;
import arckit.arcagentopenldap.domain.port.OwnWriteRegistryPort;
import arckit.arcagentopenldap.domain.port.SecretStorePort;
import arckit.arcagentopenldap.domain.model.LdapChangeType;
import org.apache.directory.server.annotations.CreateLdapServer;
import org.apache.directory.server.annotations.CreateTransport;
import org.apache.directory.server.core.annotations.ContextEntry;
import org.apache.directory.server.core.annotations.CreateDS;
import org.apache.directory.server.core.annotations.CreatePartition;
import org.apache.directory.server.core.integ.AbstractLdapTestUnit;
import org.apache.directory.server.core.integ.ApacheDSTestExtension;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.ldap.core.AttributesMapper;
import org.springframework.ldap.core.LdapTemplate;
import org.springframework.ldap.core.support.LdapContextSource;
import org.springframework.ldap.support.LdapNameBuilder;

import javax.naming.directory.Attributes;
import javax.naming.directory.BasicAttribute;
import javax.naming.directory.BasicAttributes;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** Remise des identifiants contre un Apache DS embarque ; coffre et SMTP sont simules. */
@ExtendWith(ApacheDSTestExtension.class)
@CreateDS(
        name = "arc-credentials-test",
        partitions = @CreatePartition(
                name = "example",
                suffix = "dc=example,dc=com",
                contextEntry = @ContextEntry(entryLdif =
                        "dn: dc=example,dc=com\n" +
                        "dc: example\n" +
                        "objectClass: top\n" +
                        "objectClass: domain\n\n")))
@CreateLdapServer(transports = @CreateTransport(protocol = "LDAP"))
public class LdapProvisioningHandlerCredentialsTest extends AbstractLdapTestUnit {

    private static final String BASE = "dc=example,dc=com";
    private static final String TOPIC_IDENTITY = "arc.provisioning.identity";

    private LdapTemplate ldapTemplate;
    private SecretStorePort store;
    private CredentialMailerPort mailer;
    private LdapProvisioningHandler handler;

    @BeforeEach
    void setUp() throws Exception {
        LdapContextSource source = new LdapContextSource();
        source.setUrl("ldap://localhost:" + getLdapServer().getPort());
        source.setUserDn("uid=admin,ou=system");
        source.setPassword("secret");
        source.setPooled(false);
        source.afterPropertiesSet();
        ldapTemplate = new LdapTemplate(source);
        createOu("Users");
        createOu("Services");

        store = mock(SecretStorePort.class);
        mailer = mock(CredentialMailerPort.class);
        CredentialService credentials = new CredentialService(
                new CredentialProperties(true, 24, List.of("service-account"), null, null), store, mailer);
        AgentProperties properties = new AgentProperties("ldap://LDAP01",
                new AgentProperties.Topics(TOPIC_IDENTITY, "a", "e"), false,
                new AgentProperties.Ldap("ldap://unused", BASE, "", "", "ou=Users", "ou=Groups", "",
                        Map.of("standard", "ou=Users", "service-account", "ou=Services")));
        handler = new LdapProvisioningHandler(properties, ldapTemplate, new OwnWriteRegistryPort() {
            @Override
            public void recordWrite(String dn, LdapChangeType type) {
            }

            @Override
            public boolean consumeIfOwn(String dn, LdapChangeType type) {
                return false;
            }
        }, credentials);
    }

    @Test
    void createdUserGetsTheMailedPassword_andRoutingAttributesAreNotWritten() throws Exception {
        handler.execute(order("CREATE", "jdoe", "standard",
                "email", "j@acme.fr", "arc.notify.temporaryEmail", "jdoe@gmail.com", "arc.tenant", "acme"), TOPIC_IDENTITY);

        ArgumentCaptor<String> password = ArgumentCaptor.forClass(String.class);
        verify(mailer).sendCredentials(eq("jdoe@gmail.com"), eq("jdoe"), eq("jdoe"), password.capture(), eq(false));
        Attributes entry = read("uid=jdoe,ou=Users");
        assertEquals(password.getValue(), new String((byte[]) entry.get("userPassword").get(), StandardCharsets.UTF_8));
        assertNull(entry.get("arc.tenant"));
        verify(store, never()).store(anyString(), anyString(), anyString(), anyString(), any());
    }

    @Test
    void serviceAccountPasswordGoesToTheVaultAndIsTheOneSetInTheDirectory() throws Exception {
        handler.execute(order("CREATE", "svc-erp", "service-account", "arc.tenant", "acme", "arc.product", "erp"),
                TOPIC_IDENTITY);

        ArgumentCaptor<String> password = ArgumentCaptor.forClass(String.class);
        verify(store).store(eq("acme"), eq("erp"), eq("svc-erp"), password.capture(), eq("order-svc-erp"));
        Attributes entry = read("uid=svc-erp,ou=Services");
        assertEquals(password.getValue(), new String((byte[]) entry.get("userPassword").get(), StandardCharsets.UTF_8));
        verify(mailer, never()).sendCredentials(anyString(), anyString(), anyString(), anyString(), anyBoolean());
    }

    @Test
    void vaultFailureCreatesNoAccount() {
        doThrow(new arckit.arcagentopenldap.domain.CredentialDeliveryException("coffre KO"))
                .when(store).store(anyString(), anyString(), anyString(), anyString(), any());

        assertThrows(arckit.arcagentopenldap.domain.CredentialDeliveryException.class, () -> handler.execute(
                order("CREATE", "svc-x", "service-account", "arc.tenant", "acme", "arc.product", "erp"), TOPIC_IDENTITY));
        assertThrows(org.springframework.ldap.NameNotFoundException.class, () -> read("uid=svc-x,ou=Services"));
    }

    @Test
    void resetFlagReplacesThePasswordOfAnExistingUser() throws Exception {
        handler.execute(order("CREATE", "alice", "standard", "arc.notify.email", "alice@acme.fr"), TOPIC_IDENTITY);
        Object first = read("uid=alice,ou=Users").get("userPassword").get();

        handler.execute(order("MODIFY", "alice", "standard", "arc.resetPassword", "true",
                "arc.notify.email", "alice@acme.fr"), TOPIC_IDENTITY);

        Object second = read("uid=alice,ou=Users").get("userPassword").get();
        assertNotNull(second);
        org.junit.jupiter.api.Assertions.assertNotEquals(new String((byte[]) first), new String((byte[]) second));
        verify(mailer, org.mockito.Mockito.times(2))
                .sendCredentials(eq("alice@acme.fr"), eq("alice"), eq("alice"), anyString(), eq(false));
    }

    @Test
    void replayedCreateRealignsThePasswordOfTheExistingAccount() throws Exception {
        handler.execute(order("CREATE", "bob", "standard", "arc.notify.managerEmail", "boss@acme.fr"), TOPIC_IDENTITY);
        handler.execute(order("CREATE", "bob", "standard", "arc.notify.managerEmail", "boss@acme.fr"), TOPIC_IDENTITY);

        ArgumentCaptor<String> password = ArgumentCaptor.forClass(String.class);
        verify(mailer, org.mockito.Mockito.times(2))
                .sendCredentials(eq("boss@acme.fr"), eq("bob"), eq("bob"), password.capture(), eq(true));
        assertEquals(password.getAllValues().get(1),
                new String((byte[]) read("uid=bob,ou=Users").get("userPassword").get(), StandardCharsets.UTF_8));
    }

    private static ProvisioningCommand order(String action, String uid, String accountType, String... nameValue) {
        List<ProvisioningCommand.ChangedAttribute> attrs = new ArrayList<>();
        for (int i = 0; i < nameValue.length; i += 2) {
            attrs.add(new ProvisioningCommand.ChangedAttribute(nameValue[i], null, nameValue[i + 1]));
        }
        return new ProvisioningCommand("order-" + uid, action, uid, uid, "ldap://LDAP01",
                null, null, null, attrs, null, "corr", "user", accountType, null, null);
    }

    private void createOu(String ou) {
        Attributes attrs = new BasicAttributes(true);
        BasicAttribute objectClass = new BasicAttribute("objectClass");
        objectClass.add("top");
        objectClass.add("organizationalUnit");
        attrs.put(objectClass);
        attrs.put("ou", ou);
        ldapTemplate.bind(LdapNameBuilder.newInstance(BASE).add("ou", ou).build(), null, attrs);
    }

    private Attributes read(String relativeDn) {
        return ldapTemplate.lookup(LdapNameBuilder.newInstance(relativeDn + "," + BASE).build(),
                (AttributesMapper<Attributes>) a -> a);
    }
}
