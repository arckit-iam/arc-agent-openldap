// SPDX-FileCopyrightText: 2026 Dédale Solutions
// SPDX-License-Identifier: EUPL-1.2

package arckit.arcagentopenldap.application;

import arckit.arcagentopenldap.config.CredentialProperties;
import arckit.arcagentopenldap.domain.ProvisioningCommand;
import arckit.arcagentopenldap.domain.port.CredentialMailerPort;
import arckit.arcagentopenldap.domain.port.SecretStorePort;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.security.SecureRandom;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Génère le mot de passe d'un compte créé et le remet à qui de droit :
 * <ul>
 *   <li>compte applicatif (type listé dans {@code application-account-types}) : écrit dans le coffre, sous le tenant
 *       et le produit, avant la création du compte dans l'annuaire (un échec du coffre n'abandonne aucun secret) ;</li>
 *   <li>compte utilisateur : envoyé par e-mail après la création, à l'adresse d'entreprise de la personne si elle
 *       existe, sinon à son adresse temporaire, sinon à son responsable.</li>
 * </ul>
 * Les informations d'acheminement arrivent dans les attributs de l'ordre préfixés par {@code arc.} : elles ne sont
 * jamais écrites dans l'annuaire. Le mot de passe n'est ni journalisé ni retourné par {@code toString()}.
 */
@Component
public class CredentialService {

    private static final Logger log = LoggerFactory.getLogger(CredentialService.class);

    /** Préfixe des attributs d'acheminement de l'ordre, à ne pas écrire dans l'annuaire. */
    public static final String ROUTING_PREFIX = "arc.";
    public static final String TENANT = "arc.tenant";
    public static final String PRODUCT = "arc.product";
    public static final String NOTIFY_EMAIL = "arc.notify.email";
    public static final String NOTIFY_TEMPORARY_EMAIL = "arc.notify.temporaryEmail";
    public static final String NOTIFY_MANAGER_EMAIL = "arc.notify.managerEmail";
    /** Ordre {@code MODIFY} portant {@code true} : nouveau mot de passe, remis comme à la création. */
    public static final String RESET_PASSWORD = "arc.resetPassword";

    private static final String UPPER = "ABCDEFGHJKLMNPQRSTUVWXYZ";
    private static final String LOWER = "abcdefghijkmnopqrstuvwxyz";
    private static final String DIGITS = "23456789";
    private static final String SYMBOLS = "!#$%&*+-=?@^_";
    private static final String ALL = UPPER + LOWER + DIGITS + SYMBOLS;
    private static final int MIN_LENGTH = 16;
    private static final Pattern EMAIL = Pattern.compile("[^\\s@<>,;\"()\\[\\]\\\\]+@[^\\s@<>,;\"()\\[\\]\\\\]+\\.[^\\s@<>,;\"()\\[\\]\\\\]+");

    public enum Kind { APPLICATION, USER }

    public enum RecipientType { ENTERPRISE, TEMPORARY, MANAGER }

    /** Identifiants générés pour un compte. {@code recipient} est vide pour un compte applicatif. */
    public record Issued(Kind kind, String account, String displayName, String password,
                         String recipient, RecipientType recipientType) {

        /** Un mot de passe remis par e-mail doit être changé à la première connexion. */
        public boolean mustChange() {
            return kind == Kind.USER;
        }

        @Override
        public String toString() {
            return "Issued[kind=" + kind + ", account=" + account + "]";
        }
    }

    private final CredentialProperties properties;
    private final SecretStorePort secretStore;
    private final CredentialMailerPort mailer;
    private final SecureRandom random = new SecureRandom();

    @Autowired
    public CredentialService(CredentialProperties properties, SecretStorePort secretStore,
                             CredentialMailerPort mailer) {
        this.properties = properties;
        this.secretStore = secretStore;
        this.mailer = mailer;
    }

    /** Service inactif : aucun mot de passe posé, comportement historique des agents. */
    public static CredentialService disabled() {
        return new CredentialService(new CredentialProperties(false, 0, List.of(), null, null), null, null);
    }

    public boolean isEnabled() {
        return properties != null && properties.enabled();
    }

    /** L'ordre demande-t-il un nouveau mot de passe ({@code arc.resetPassword=true}) ? */
    public boolean isResetRequested(ProvisioningCommand command) {
        return isEnabled() && Boolean.parseBoolean(attribute(command, RESET_PASSWORD));
    }

    public static boolean isRoutingAttribute(String name) {
        return name != null && name.startsWith(ROUTING_PREFIX);
    }

    /**
     * Prépare les identifiants du compte : valide l'acheminement, génère le mot de passe et, pour un compte
     * applicatif, l'écrit dans le coffre. À appeler avant de toucher à l'annuaire.
     *
     * @return {@code null} si le service est inactif
     * @throws IllegalArgumentException si l'ordre ne permet pas de remettre les identifiants
     */
    public Issued issue(ProvisioningCommand command) {
        if (!isEnabled()) {
            return null;
        }
        String account = command.identityId();
        if (account == null || account.isBlank()) {
            throw new IllegalArgumentException("Identifiant du compte absent (orderId=" + command.orderId() + ")");
        }
        if (isApplicationType(command.accountType())) {
            String tenant = required(command, TENANT);
            String product = required(command, PRODUCT);
            String password = generatePassword();
            secretStore.store(tenant, product, account, password, command.orderId());
            log.info("Identifiants ecrits dans le coffre: orderId={} account={} tenant={} product={}",
                    command.orderId(), account, tenant, product);
            return new Issued(Kind.APPLICATION, account, command.identityName(), password, null, null);
        }
        return issueForUser(command, account);
    }

    private Issued issueForUser(ProvisioningCommand command, String account) {
        String enterprise = validEmail(attribute(command, NOTIFY_EMAIL));
        String temporary = validEmail(attribute(command, NOTIFY_TEMPORARY_EMAIL));
        String manager = validEmail(attribute(command, NOTIFY_MANAGER_EMAIL));
        String recipient;
        RecipientType type;
        if (enterprise != null) {
            recipient = enterprise;
            type = RecipientType.ENTERPRISE;
        } else if (temporary != null) {
            recipient = temporary;
            type = RecipientType.TEMPORARY;
        } else if (manager != null) {
            recipient = manager;
            type = RecipientType.MANAGER;
        } else {
            throw new IllegalArgumentException("Aucun destinataire valide pour remettre les identifiants "
                    + "(ni adresse d'entreprise, ni adresse temporaire, ni responsable): orderId=" + command.orderId());
        }
        return new Issued(Kind.USER, account, command.identityName(), generatePassword(), recipient, type);
    }

    /** Envoie les identifiants d'un compte utilisateur ; sans effet pour un compte applicatif. */
    public void deliver(Issued issued) {
        if (issued == null || issued.kind() != Kind.USER) {
            return;
        }
        mailer.sendCredentials(issued.recipient(), issued.account(), issued.displayName(), issued.password(),
                issued.recipientType() == RecipientType.MANAGER);
        log.info("Identifiants envoyes: account={} destinataire={}", issued.account(), issued.recipientType());
    }

    private boolean isApplicationType(String accountType) {
        List<String> types = properties.applicationAccountTypes();
        return accountType != null && types != null && types.stream()
                .anyMatch(t -> t != null && t.trim().equalsIgnoreCase(accountType.trim()));
    }

    private String generatePassword() {
        int length = Math.max(MIN_LENGTH, properties.passwordLength());
        char[] chars = new char[length];
        // Au moins un caractère de chaque famille (complexité exigée par Active Directory), le reste au hasard.
        chars[0] = pick(UPPER);
        chars[1] = pick(LOWER);
        chars[2] = pick(DIGITS);
        chars[3] = pick(SYMBOLS);
        for (int i = 4; i < length; i++) {
            chars[i] = pick(ALL);
        }
        for (int i = length - 1; i > 0; i--) {
            int j = random.nextInt(i + 1);
            char tmp = chars[i];
            chars[i] = chars[j];
            chars[j] = tmp;
        }
        return new String(chars);
    }

    private char pick(String alphabet) {
        return alphabet.charAt(random.nextInt(alphabet.length()));
    }

    private static String required(ProvisioningCommand command, String name) {
        String value = attribute(command, name);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Attribut obligatoire absent pour ranger les identifiants dans le coffre: "
                    + name + " (orderId=" + command.orderId() + ")");
        }
        return value.trim();
    }

    private static String validEmail(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.length() <= 254 && EMAIL.matcher(trimmed).matches() ? trimmed : null;
    }

    private static String attribute(ProvisioningCommand command, String name) {
        if (command.attributes() == null) {
            return null;
        }
        return command.attributes().stream()
                .filter(a -> a != null && a.name() != null && a.newValue() != null
                        && a.name().toLowerCase(Locale.ROOT).equals(name.toLowerCase(Locale.ROOT)))
                .map(a -> a.newValue().toString())
                .findFirst().orElse(null);
    }
}
