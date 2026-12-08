package ar.edu.utn.frc.tup.p4.services.coinholds;

import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;

/**
 * Lifetimes of a coin hold. The factory values come from application.properties
 * ({@link HoldsProperties}); the ones in force, which Backoffice may change, from
 * the parameter cache of the t08.holds.* keys.
 */
public interface HoldTtlSettings {

    /**
     * Lifetime of a direct purchase hold, decided by Accounting.
     * @return the lifetime in seconds
     */
    Long directPurchaseTtlSeconds();

    /**
     * Longest lifetime Market may ask for an auction bid, also when extending.
     * @return the cap in seconds
     */
    Long auctionMaxTtlSeconds();

    /**
     * Longest lifetime Market may ask for a collective goal contribution.
     * @return the cap in seconds
     */
    Long collectiveMaxTtlSeconds();

    /**
     * Lifetimes in force for one organization; the factory ones are global.
     * @param organizationId organization of the account, or null for the global values
     * @return the lifetimes of that organization
     */
    default HoldTtlSettings forOrganization(String organizationId) {
        return this;
    }

    /**
     * Returns the cap of the lifetime Market asks for a hold of the given order type.
     * @param orderType AUCTION_BID or COLLECTIVE_PURCHASE
     * @return the cap in seconds
     * @throws IllegalArgumentException for a direct purchase or a legacy casino buy-in
     */
    default long maxTtlSecondsFor(HoldOrderType orderType) {
        return switch (orderType) {
            case AUCTION_BID -> auctionMaxTtlSeconds();
            case COLLECTIVE_PURCHASE -> collectiveMaxTtlSeconds();
            case DIRECT_PURCHASE, CASINO_BUY_IN -> throw new IllegalArgumentException(
                    "A direct purchase or legacy casino buy-in hold takes the TTL Accounting decides");
        };
    }
}
