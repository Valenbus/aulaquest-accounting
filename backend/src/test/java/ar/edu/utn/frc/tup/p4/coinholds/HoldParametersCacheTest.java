package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.services.catalog.ParameterCatalog;
import ar.edu.utn.frc.tup.p4.services.coinholds.HoldsProperties;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.HoldParameterUpdate;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.HoldParametersCache;
import java.math.BigDecimal;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The t08.holds.* lifetimes in force: factory values and effective values per organization. */
class HoldParametersCacheTest {
    private static final String DIRECT = ParameterCatalog.DIRECT_PURCHASE_TTL_KEY;
    private static final String AUCTION = ParameterCatalog.AUCTION_MAX_TTL_KEY;
    private static final String COLLECTIVE = ParameterCatalog.COLLECTIVE_MAX_TTL_KEY;
    private static final String ORGANIZATION = "7b1f9a2c-3d4e-4f50-8a6b-9c0d1e2f3a4b";
    private static final String OTHER_ORGANIZATION = "11111111-1111-4111-8111-111111111111";

    private final HoldParametersCache cache = new HoldParametersCache(new HoldsProperties(300L, 1_382_400L,
            5_443_200L));

    @Test
    @DisplayName("Arranca con los valores de fabrica, iguales para todas las organizaciones")
    void startsWithTheFactoryValues() {
        assertEquals(300L, cache.directPurchaseTtlSeconds());
        assertEquals(1_382_400L, cache.forOrganization(ORGANIZATION).auctionMaxTtlSeconds());
        assertEquals(5_443_200L, cache.forOrganization(ORGANIZATION).maxTtlSecondsFor(
                HoldOrderType.COLLECTIVE_PURCHASE));
    }

    @Test
    @DisplayName("El tope de las monedas a mano es el de la organizacion del trabajo en curso")
    void theCoinGrantLimitIsTheOneOfTheOrganizationInProgress() {
        String key = ParameterCatalog.COIN_GRANT_MAX_AMOUNT_KEY;
        assertEquals(HoldParameterUpdate.UPDATED, cache.apply(ORGANIZATION, key, 30L));
        assertEquals(HoldParameterUpdate.REJECTED, cache.apply(ORGANIZATION, key, 0L));

        try (OrganizationContext.Scope ignored = OrganizationContext.open(ORGANIZATION)) {
            assertEquals(0, new BigDecimal("30").compareTo(cache.maxAmount()));
        }
        try (OrganizationContext.Scope ignored = OrganizationContext.open(OTHER_ORGANIZATION)) {
            assertEquals(0, BigDecimal.valueOf(ParameterCatalog.COIN_GRANT_MAX_AMOUNT_DEFAULT)
                    .compareTo(cache.maxAmount()));
        }
    }

    @Test
    @DisplayName("El valor de una organizacion vale solo para ella")
    void anOrganizationValueStaysInThatOrganization() {
        assertEquals(HoldParameterUpdate.UPDATED, cache.apply(ORGANIZATION, AUCTION, 3_600L));

        assertEquals(3_600L, cache.forOrganization(ORGANIZATION).auctionMaxTtlSeconds());
        assertEquals(1_382_400L, cache.auctionMaxTtlSeconds());
        assertEquals(1_382_400L, cache.forOrganization(OTHER_ORGANIZATION).auctionMaxTtlSeconds());
    }

    @Test
    @DisplayName("Una organizacion que recibe el valor de fabrica no cambia el vigente")
    void anOrganizationThatReceivesTheFactoryValueIsUnchanged() {
        assertEquals(HoldParameterUpdate.UNCHANGED, cache.apply(ORGANIZATION, COLLECTIVE, 5_443_200L));
    }

    @Test
    @DisplayName("Un valor fuera de las reglas del catalogo deja el anterior")
    void aValueOutsideTheCatalogRulesKeepsThePreviousOne() {
        assertEquals(HoldParameterUpdate.REJECTED, cache.apply(ORGANIZATION, DIRECT, 86_401L));

        assertEquals(300L, cache.directPurchaseTtlSeconds());
        assertEquals(300L, cache.forOrganization(ORGANIZATION).directPurchaseTtlSeconds());
    }

    @Test
    @DisplayName("Los limites del catalogo se aceptan")
    void theCatalogBoundsAreAccepted() {
        assertEquals(HoldParameterUpdate.UPDATED, cache.apply(ORGANIZATION, DIRECT, 60L));
        assertEquals(HoldParameterUpdate.UPDATED, cache.apply(ORGANIZATION, COLLECTIVE, 7_776_000L));
    }

    @Test
    @DisplayName("Solo atiende las tres claves t08.holds.*")
    void onlyTheThreeHoldKeys() {
        assertTrue(HoldParametersCache.handles(DIRECT));
        assertFalse(HoldParametersCache.handles("PAR-12"));
        assertFalse(HoldParametersCache.handles(null));
        assertThrows(NullPointerException.class, () -> cache.apply(null, DIRECT, 60L));
        assertThrows(IllegalArgumentException.class, () -> cache.apply(ORGANIZATION, "PAR-12", 5L));
        assertThrows(IllegalArgumentException.class, () -> cache.valueOf(null, "PAR-12"));
    }

    @Test
    @DisplayName("Sin organizacion se usan los valores de fabrica")
    void withoutAnOrganizationTheFactoryValuesApply() {
        assertSame(cache, cache.forOrganization(null));
    }
}
