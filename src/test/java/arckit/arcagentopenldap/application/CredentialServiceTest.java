// SPDX-FileCopyrightText: 2026 Dédale Solutions
// SPDX-License-Identifier: EUPL-1.2

package arckit.arcagentopenldap.application;

import arckit.arcagentopenldap.config.CredentialProperties;
import arckit.arcagentopenldap.domain.ProvisioningCommand;
import arckit.arcagentopenldap.domain.port.CredentialMailerPort;
import arckit.arcagentopenldap.domain.port.SecretStorePort;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class CredentialServiceTest {

    private SecretStorePort store;
    private CredentialMailerPort mailer;
    private CredentialService service;

    @BeforeEach
    void setUp() {
        store = mock(SecretStorePort.class);
        mailer = mock(CredentialMailerPort.class);
        service = new CredentialService(
                new CredentialProperties(true, 24, List.of("service-account"), null, null), store, mailer);
    }

    private static ProvisioningCommand command(String accountType, String... nameValue) {
        List<ProvisioningCommand.ChangedAttribute> attrs = new ArrayList<>();
        for (int i = 0; i < nameValue.length; i += 2) {
            attrs.add(new ProvisioningCommand.ChangedAttribute(nameValue[i], null, nameValue[i + 1]));
        }
        return new ProvisioningCommand("order-1", "CREATE", "jdupont", "Jean Dupont", "ad://AD01",
                null, null, null, attrs, null, "account:jdupont", "user", accountType, null, null);
    }

    @Test
    void disabled_issuesNothing() {
        assertThat(CredentialService.disabled().issue(command("standard"))).isNull();
        CredentialService.disabled().deliver(null);
    }

    @Test
    void applicationAccount_isStoredInTheVaultByTenantAndProduct_andNotMailed() {
        CredentialService.Issued issued = service.issue(command("service-account",
                "arc.tenant", "acme", "arc.product", "erp", "arc.notify.managerEmail", "boss@acme.fr"));

        assertThat(issued.kind()).isEqualTo(CredentialService.Kind.APPLICATION);
        verify(store).store(eq("acme"), eq("erp"), eq("jdupont"), eq(issued.password()), eq("order-1"));
        service.deliver(issued);
        verifyNoInteractions(mailer);
    }

    @Test
    void applicationAccount_withoutTenantOrProduct_isRefusedAndNothingIsStored() {
        assertThatThrownBy(() -> service.issue(command("service-account", "arc.product", "erp")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("arc.tenant");
        assertThatThrownBy(() -> service.issue(command("service-account", "arc.tenant", "acme")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("arc.product");
        verify(store, never()).store(anyString(), anyString(), anyString(), anyString(), any());
    }

    @Test
    void userAccount_goesToTheEnterpriseEmailFirst() {
        CredentialService.Issued issued = service.issue(command("standard",
                "arc.notify.email", "jean@acme.fr", "arc.notify.temporaryEmail", "jean@gmail.com",
                "arc.notify.managerEmail", "boss@acme.fr"));
        service.deliver(issued);

        assertThat(issued.mustChange()).isTrue();
        verify(mailer).sendCredentials(eq("jean@acme.fr"), eq("jdupont"), eq("Jean Dupont"),
                eq(issued.password()), eq(false));
        verifyNoInteractions(store);
    }

    @Test
    void userAccount_fallsBackOnTheTemporaryEmail() {
        CredentialService.Issued issued = service.issue(command("standard",
                "arc.notify.temporaryEmail", "jean@gmail.com", "arc.notify.managerEmail", "boss@acme.fr"));
        service.deliver(issued);

        verify(mailer).sendCredentials(eq("jean@gmail.com"), anyString(), anyString(), anyString(), eq(false));
    }

    @Test
    void userAccount_withoutAnyAddress_goesToTheManager() {
        CredentialService.Issued issued = service.issue(command("standard",
                "arc.notify.email", " ", "arc.notify.managerEmail", "boss@acme.fr"));
        service.deliver(issued);

        verify(mailer).sendCredentials(eq("boss@acme.fr"), anyString(), anyString(), anyString(), eq(true));
    }

    @Test
    void userAccount_withoutRecipient_isRefused() {
        assertThatThrownBy(() -> service.issue(command("standard")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("destinataire");
    }

    @Test
    void invalidAddressesAreSkipped_includingHeaderInjection() {
        CredentialService.Issued issued = service.issue(command("standard",
                "arc.notify.email", "jean@acme.fr\r\nBcc: attacker@evil.com",
                "arc.notify.temporaryEmail", "pas-une-adresse",
                "arc.notify.managerEmail", "boss@acme.fr"));

        assertThat(issued.recipient()).isEqualTo("boss@acme.fr");
    }

    @Test
    void generatedPasswordsAreComplexAndDifferent() {
        String first = service.issue(command("standard", "arc.notify.email", "a@b.fr")).password();
        String second = service.issue(command("standard", "arc.notify.email", "a@b.fr")).password();

        assertThat(first).hasSize(24).isNotEqualTo(second)
                .matches(".*[A-Z].*").matches(".*[a-z].*").matches(".*[0-9].*").matches(".*[^A-Za-z0-9].*");
    }

    @Test
    void passwordIsNeverPartOfToString() {
        CredentialService.Issued issued = service.issue(command("standard", "arc.notify.email", "a@b.fr"));

        assertThat(issued.toString()).doesNotContain(issued.password());
    }

    @Test
    void resetRequest_isReadFromTheRoutingAttribute() {
        assertThat(service.isResetRequested(command("standard", "arc.resetPassword", "true"))).isTrue();
        assertThat(service.isResetRequested(command("standard", "arc.resetPassword", "false"))).isFalse();
        assertThat(service.isResetRequested(command("standard"))).isFalse();
        assertThat(CredentialService.isRoutingAttribute("arc.tenant")).isTrue();
        assertThat(CredentialService.isRoutingAttribute("mail")).isFalse();
        verify(mailer, never()).sendCredentials(anyString(), anyString(), anyString(), anyString(), anyBoolean());
    }
}
