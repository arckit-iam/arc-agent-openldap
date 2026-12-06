// SPDX-FileCopyrightText: 2026 Dédale Solutions
// SPDX-License-Identifier: EUPL-1.2

package arckit.arcagentopenldap.domain;

/** Les identifiants d'un compte n'ont pas pu être stockés ou remis. Le message ne contient jamais le mot de passe. */
public class CredentialDeliveryException extends RuntimeException {

    public CredentialDeliveryException(String message) {
        super(message);
    }

    public CredentialDeliveryException(String message, Throwable cause) {
        super(message, cause);
    }
}
