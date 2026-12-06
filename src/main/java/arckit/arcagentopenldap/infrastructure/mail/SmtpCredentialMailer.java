// SPDX-FileCopyrightText: 2026 Dédale Solutions
// SPDX-License-Identifier: EUPL-1.2

package arckit.arcagentopenldap.infrastructure.mail;

import arckit.arcagentopenldap.config.CredentialProperties;
import arckit.arcagentopenldap.domain.CredentialDeliveryException;
import arckit.arcagentopenldap.domain.port.CredentialMailerPort;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

/** Envoi des identifiants par SMTP ({@code spring.mail.*}). */
@Component
public class SmtpCredentialMailer implements CredentialMailerPort {

    private static final String DEFAULT_SUBJECT = "Vos identifiants de connexion";

    private final ObjectProvider<JavaMailSender> sender;
    private final CredentialProperties.Mail mail;

    @Autowired
    public SmtpCredentialMailer(ObjectProvider<JavaMailSender> sender, CredentialProperties properties) {
        this.sender = sender;
        this.mail = properties.mail();
    }

    @Override
    public void sendCredentials(String to, String account, String displayName, String password, boolean viaManager) {
        JavaMailSender mailSender = sender.getIfAvailable();
        if (mailSender == null || mail == null || mail.from() == null || mail.from().isBlank()) {
            throw new CredentialDeliveryException("Envoi d'e-mail non configure (spring.mail.host, arc.agent.credentials.mail.from)");
        }
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(mail.from());
        message.setTo(to);
        message.setSubject(mail.subject() != null && !mail.subject().isBlank() ? mail.subject() : DEFAULT_SUBJECT);
        message.setText(body(account, displayName, password, viaManager));
        try {
            mailSender.send(message);
        } catch (MailException e) {
            // Le message d'erreur du serveur SMTP ne contient pas le corps du message.
            throw new CredentialDeliveryException("Envoi des identifiants impossible (compte " + account + "): "
                    + e.getClass().getSimpleName(), e);
        }
    }

    static String body(String account, String displayName, String password, boolean viaManager) {
        String name = displayName != null && !displayName.isBlank() ? displayName : account;
        StringBuilder text = new StringBuilder();
        if (viaManager) {
            text.append("Bonjour,\n\n")
                    .append("Le compte de ").append(name).append(" vient d'être créé. Aucune adresse n'étant renseignée ")
                    .append("pour cette personne, ses identifiants vous sont envoyés en tant que responsable : ")
                    .append("transmettez-les lui de façon sécurisée.\n\n");
        } else {
            text.append("Bonjour ").append(name).append(",\n\n")
                    .append("Votre compte vient d'être créé.\n\n");
        }
        text.append("Identifiant : ").append(account).append('\n')
                .append("Mot de passe provisoire : ").append(password).append("\n\n")
                .append("Ce mot de passe doit être changé à la première connexion. ")
                .append("Ne transférez pas ce message et supprimez-le après usage.\n");
        return text.toString();
    }
}
