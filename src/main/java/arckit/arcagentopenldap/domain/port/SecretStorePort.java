// SPDX-FileCopyrightText: 2026 Dédale Solutions
// SPDX-License-Identifier: EUPL-1.2

package arckit.arcagentopenldap.domain.port;

/** Coffre des identifiants des comptes applicatifs. */
public interface SecretStorePort {

    /** Écrit une nouvelle version du secret du compte, sous le tenant et le produit. */
    void store(String tenant, String product, String account, String password, String orderId);
}
