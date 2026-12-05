// SPDX-FileCopyrightText: 2026 Dédale Solutions
// SPDX-License-Identifier: EUPL-1.2

package arckit.arcagentopenldap.domain.port;

import arckit.arcagentopenldap.domain.model.LdapChange;

/** Publication d'un changement sur les topics de synchronisation {@code arc.sync.*}. */
public interface SyncEventPublisherPort {

    /**
     * Publie les événements ARC issus du changement et ne rend la main qu'une fois la publication acquittée.
     *
     * @throws RuntimeException si la publication échoue
     */
    void publish(LdapChange change);
}
