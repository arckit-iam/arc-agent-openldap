// SPDX-FileCopyrightText: 2026 Dédale Solutions
// SPDX-License-Identifier: EUPL-1.2

package arckit.arcagentopenldap.domain.port;

/** Envoi des identifiants d'un compte utilisateur. */
public interface CredentialMailerPort {

    /**
     * @param viaManager {@code true} : le destinataire est le responsable de la personne, qui doit lui transmettre
     *                   les identifiants
     */
    void sendCredentials(String to, String account, String displayName, String password, boolean viaManager);
}
