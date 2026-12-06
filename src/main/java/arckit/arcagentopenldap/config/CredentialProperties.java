// SPDX-FileCopyrightText: 2026 Dédale Solutions
// SPDX-License-Identifier: EUPL-1.2

package arckit.arcagentopenldap.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

/**
 * Remise des identifiants des comptes créés. L'agent génère lui-même le mot de passe : il ne transite jamais par
 * Kafka ni par arc-publisher.
 *
 * @param enabled                 {@code false} : aucun mot de passe n'est posé (comportement historique)
 * @param passwordLength          longueur du mot de passe généré
 * @param applicationAccountTypes types de compte rangés dans le coffre ; les autres types sont remis par e-mail
 */
@ConfigurationProperties(prefix = "arc.agent.credentials")
public record CredentialProperties(
        boolean enabled,
        int passwordLength,
        List<String> applicationAccountTypes,
        Vault vault,
        Mail mail
) {
    /**
     * @param authMethod {@code token} (jeton dans {@code token}) ou {@code kubernetes} (jeton du ServiceAccount du pod)
     * @param mount      moteur KV v2 ; le secret est écrit sous {@code <mount>/<tenant>/<produit>/<compte>}
     */
    public record Vault(
            String url,
            String mount,
            String authMethod,
            String token,
            String role,
            String jwtPath,
            int timeoutSeconds
    ) {}

    public record Mail(String from, String subject) {}
}
