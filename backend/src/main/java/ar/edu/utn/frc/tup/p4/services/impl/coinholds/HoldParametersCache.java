package ar.edu.utn.frc.tup.p4.services.impl.coinholds;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.dtos.catalog.ParameterCatalogEntry.IntegerRules;
import ar.edu.utn.frc.tup.p4.services.catalog.ParameterCatalog;
import ar.edu.utn.frc.tup.p4.services.coinholds.HoldTtlSettings;
import ar.edu.utn.frc.tup.p4.services.coins.CoinGrantLimits;
import ar.edu.utn.frc.tup.p4.services.coinholds.HoldsProperties;
import java.math.BigDecimal;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

// Los tres TTL de los holds de monedas son parametros dinamicos de Backoffice
// (t08.holds.*, READY desde la version 3 del catalogo), y en Backoffice cada
// organizacion puede pisar el valor global. El endpoint /effective no informa si
// el valor viene del override o del global: siempre devuelve la organizacion
// pedida. Por eso la cache guarda el valor efectivo por organizacion y usa los de
// fabrica de application.properties hasta leerla. Un valor fuera de las reglas
// del catalogo no se aplica: queda el anterior y un WARN. Un valor nuevo solo vale
// para los holds que se crean o extienden despues; los que ya existen conservan
// su vencimiento. El tope de las monedas movidas a mano comparte esta cache
// porque se lee igual; su valor de fabrica sale del catalogo.
/** Factory and per-organization values of the Accounting parameters in force. */
public final class HoldParametersCache implements HoldTtlSettings, CoinGrantLimits {

    /** Log of the cache. */
    private static final Logger LOGGER = LoggerFactory.getLogger(HoldParametersCache.class);

    /** Keys this cache answers for. */
    public static final Set<String> KEYS = Set.of(ParameterCatalog.DIRECT_PURCHASE_TTL_KEY,
            ParameterCatalog.AUCTION_MAX_TTL_KEY, ParameterCatalog.COLLECTIVE_MAX_TTL_KEY,
            ParameterCatalog.COIN_GRANT_MAX_AMOUNT_KEY);

    /** Factory fallback of each key. */
    private final Map<String, Long> factory;
    /** Value Backoffice resolves for each organization read so far, by key. */
    private final Map<String, Map<String, Long>> byOrganization = new ConcurrentHashMap<>();

    /**
     * Starts from the factory values.
     * @param properties values of application.properties
     */
    public HoldParametersCache(HoldsProperties properties) {
        Objects.requireNonNull(properties, "factory");
        this.factory = Map.of(ParameterCatalog.DIRECT_PURCHASE_TTL_KEY, properties.directPurchaseTtlSeconds(),
                ParameterCatalog.AUCTION_MAX_TTL_KEY, properties.auctionMaxTtlSeconds(),
                ParameterCatalog.COLLECTIVE_MAX_TTL_KEY, properties.collectiveMaxTtlSeconds(),
                ParameterCatalog.COIN_GRANT_MAX_AMOUNT_KEY, ParameterCatalog.COIN_GRANT_MAX_AMOUNT_DEFAULT);
    }

    /**
     * Whether the key is one of the hold parameters.
     * @param key parameter key, may be null
     * @return true for a t08.holds.* key this cache keeps
     */
    public static boolean handles(String key) {
        return key != null && KEYS.contains(key);
    }

    /**
     * Applies a value that Backoffice reports, if it follows the rules of the catalog.
     * @param organizationId organization of the effective value
     * @param key one of {@link #KEYS}
     * @param value the new value
     * @return what happened to the value in force
     */
    public HoldParameterUpdate apply(String organizationId, String key, long value) {
        String organization = Objects.requireNonNull(organizationId, "organizationId");
        if (!handles(key)) {
            throw new IllegalArgumentException("Not a hold parameter: " + key);
        }
        IntegerRules rules = ParameterCatalog.rulesOf(key).orElseThrow();
        if (value < rules.min() || value > rules.max()) {
            // Lo loguea el refresher, una sola vez por valor rechazado.
            return HoldParameterUpdate.REJECTED;
        }
        long inForce = valueOf(organization, key);
        Map<String, Long> values = byOrganization.computeIfAbsent(organization,
                ignored -> new ConcurrentHashMap<>());
        values.put(key, value);
        if (inForce == value) {
            return HoldParameterUpdate.UNCHANGED;
        }
        LOGGER.info("Hold parameter {} ({}) changed from {} to {}", key, organization, inForce, value);
        return HoldParameterUpdate.UPDATED;
    }

    /**
     * Value in force of a key: the organization one once read, else the factory one.
     * @param organizationId organization, or null for the factory fallback
     * @param key one of {@link #KEYS}
     * @return the value in seconds
     */
    public long valueOf(String organizationId, String key) {
        if (!handles(key)) {
            throw new IllegalArgumentException("Not a hold parameter: " + key);
        }
        Map<String, Long> own = organizationId == null ? null : byOrganization.get(organizationId);
        Long value = own == null ? null : own.get(key);
        return value == null ? factory.get(key) : value;
    }

    @Override
    public BigDecimal maxAmount() {
        return BigDecimal.valueOf(valueOf(OrganizationContext.require(), ParameterCatalog.COIN_GRANT_MAX_AMOUNT_KEY));
    }

    @Override
    public HoldTtlSettings forOrganization(String organizationId) {
        return organizationId == null ? this : new OrganizationTtl(organizationId);
    }

    @Override
    public Long directPurchaseTtlSeconds() {
        return valueOf(null, ParameterCatalog.DIRECT_PURCHASE_TTL_KEY);
    }

    @Override
    public Long auctionMaxTtlSeconds() {
        return valueOf(null, ParameterCatalog.AUCTION_MAX_TTL_KEY);
    }

    @Override
    public Long collectiveMaxTtlSeconds() {
        return valueOf(null, ParameterCatalog.COLLECTIVE_MAX_TTL_KEY);
    }

    /** Lifetimes in force for one organization. */
    private final class OrganizationTtl implements HoldTtlSettings {

        /** Organization the values are read for. */
        private final String organizationId;

        private OrganizationTtl(String organization) {
            this.organizationId = organization;
        }

        @Override
        public Long directPurchaseTtlSeconds() {
            return valueOf(organizationId, ParameterCatalog.DIRECT_PURCHASE_TTL_KEY);
        }

        @Override
        public Long auctionMaxTtlSeconds() {
            return valueOf(organizationId, ParameterCatalog.AUCTION_MAX_TTL_KEY);
        }

        @Override
        public Long collectiveMaxTtlSeconds() {
            return valueOf(organizationId, ParameterCatalog.COLLECTIVE_MAX_TTL_KEY);
        }
    }
}
