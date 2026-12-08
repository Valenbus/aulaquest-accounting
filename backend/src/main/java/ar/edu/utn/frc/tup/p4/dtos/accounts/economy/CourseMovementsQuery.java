package ar.edu.utn.frc.tup.p4.dtos.accounts.economy;

import ar.edu.utn.frc.tup.p4.dtos.FieldErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.FieldErrorDetail;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerHistoryQuery;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemTransitionType;
import ar.edu.utn.frc.tup.p4.entity.lives.LifeMovementType;
import ar.edu.utn.frc.tup.p4.exceptions.coins.InvalidHistoryQueryException;

import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Paging, window and filters of the movements of a cohort. Every filter is optional and the
 * filters add up: a movement is listed when its ledger is one of the resources asked for (all when
 * none is), its kind is one of the movement types asked for (all when none is) and its student is
 * one of the students asked for (all when none is). A movement asked for by who performed it is
 * always a coins or lives entry: an item movement has no person behind it, so it never matches.
 * @param page zero-based page number
 * @param size page size, up to {@link LedgerHistoryQuery#MAX_PAGE_SIZE}
 * @param from inclusive lower bound, null when not filtered
 * @param to exclusive upper bound, null when not filtered
 * @param resources ledgers to list; empty for all
 * @param coinTypes coins kinds to list; with every type set empty, all kinds
 * @param lifeTypes lives kinds to list; with every type set empty, all kinds
 * @param itemTypes item kinds to list; with every type set empty, all kinds
 * @param studentIds students to list; empty for all
 * @param requestedBy people who performed the movement (a manual grant or a reversal); empty for all
 * @param grouping what a page counts: entries, or whole transactions (#456)
 * @param match how the resource and the type filters combine; ALL unless {@code match=any}
 * @param coins side and bounds of the coins amount; {@link CoinsAmountFilter#NONE} when not filtered
 */
@SuppressWarnings("PMD.CommentSize") // one @param per component
public record CourseMovementsQuery(int page, int size, Instant from, Instant to, Set<MovementResource> resources,
                                   Set<CoinMovementType> coinTypes, Set<LifeMovementType> lifeTypes,
                                   Set<ItemTransitionType> itemTypes, Set<String> studentIds,
                                   Set<String> requestedBy, MovementGrouping grouping, MovementMatch match,
                                   CoinsAmountFilter coins) {

    /** Most students one request may name: the front sends the matches of a name search. */
    public static final int MAX_STUDENTS = 100;
    private static final int IDENTIFIER_LENGTH = 36;
    private static final String RESOURCE = "resource";
    private static final String MOVEMENT_TYPE = "movement_type";
    private static final String STUDENT_ID = "student_id";
    private static final String REQUESTED_BY = "requested_by";
    private static final String GROUP = "group";
    private static final String MATCH = "match";

    /**
     * Validates paging and window with the rules of the student histories, and copies the sets.
     * @throws InvalidHistoryQueryException on an invalid page, size or window
     */
    public CourseMovementsQuery {
        new LedgerHistoryQuery(page, size, from, to);
        resources = Set.copyOf(resources);
        coinTypes = Set.copyOf(coinTypes);
        lifeTypes = Set.copyOf(lifeTypes);
        itemTypes = Set.copyOf(itemTypes);
        studentIds = Set.copyOf(studentIds);
        requestedBy = Set.copyOf(requestedBy);
        Objects.requireNonNull(grouping, "grouping");
        Objects.requireNonNull(match, "match");
        Objects.requireNonNull(coins, "coins");
    }

    /**
     * Query from the request parameters.
     * @param page zero-based page number
     * @param size page size
     * @param from inclusive lower bound, null when not filtered
     * @param to exclusive upper bound, null when not filtered
     * @param resources names of {@link MovementResource}, null or empty for all
     * @param movementTypes names of a coins, lives or item kind, null or empty for all
     * @param studentIds external student identifiers, null or empty for all
     * @return the query
     * @throws InvalidHistoryQueryException on an unknown name, an invalid student id or paging
     */
    public static CourseMovementsQuery of(int page, int size, ZonedDateTime from, ZonedDateTime to,
                                          List<String> resources, List<String> movementTypes,
                                          List<String> studentIds) {
        Set<MovementResource> parsedResources = EnumSet.noneOf(MovementResource.class);
        for (String value : nonNull(resources)) {
            parsedResources.add(parse(MovementResource.class, value, RESOURCE));
        }
        Set<CoinMovementType> coins = EnumSet.noneOf(CoinMovementType.class);
        Set<LifeMovementType> lives = EnumSet.noneOf(LifeMovementType.class);
        Set<ItemTransitionType> items = EnumSet.noneOf(ItemTransitionType.class);
        for (String value : nonNull(movementTypes)) {
            String name = normalized(value, MOVEMENT_TYPE);
            if (isConstant(CoinMovementType.class, name)) {
                coins.add(CoinMovementType.valueOf(name));
            } else if (isConstant(LifeMovementType.class, name)) {
                lives.add(LifeMovementType.valueOf(name));
            } else if (isConstant(ItemTransitionType.class, name)) {
                items.add(ItemTransitionType.valueOf(name));
            } else {
                throw invalid(MOVEMENT_TYPE);
            }
        }
        Set<String> students = new LinkedHashSet<>();
        for (String value : nonNull(studentIds)) {
            if (value == null || value.isBlank() || value.trim().length() > IDENTIFIER_LENGTH) {
                throw invalid(STUDENT_ID);
            }
            students.add(value.trim());
        }
        if (students.size() > MAX_STUDENTS) {
            throw new InvalidHistoryQueryException("Too many students in one request",
                    FieldErrorDetail.outOfRange(STUDENT_ID, 1, MAX_STUDENTS));
        }
        return new CourseMovementsQuery(page, size, from == null ? null : from.toInstant(),
                to == null ? null : to.toInstant(), parsedResources, coins, lives, items, students, Set.of(),
                MovementGrouping.ENTRY, MovementMatch.ALL, CoinsAmountFilter.NONE);
    }

    /**
     * The same query, paged as the {@code group} parameter asks.
     * @param group {@code transaction} for whole transactions; null or blank pages by entry
     * @return the query with its grouping
     * @throws InvalidHistoryQueryException on any other value
     */
    public CourseMovementsQuery groupedBy(String group) {
        MovementGrouping parsed = MovementGrouping.ENTRY;
        if (group != null && !group.isBlank()) {
            if (!MovementGrouping.TRANSACTION_PARAMETER.equalsIgnoreCase(group.trim())) {
                throw invalid(GROUP);
            }
            parsed = MovementGrouping.TRANSACTION;
        }
        return new CourseMovementsQuery(page, size, from, to, resources, coinTypes, lifeTypes, itemTypes,
                studentIds, requestedBy, parsed, match, coins);
    }

    /**
     * The same query, keeping only what these people performed.
     * @param performers person UUIDs who performed the movement, null or empty for anyone
     * @return the query with that filter
     * @throws InvalidHistoryQueryException on an invalid id
     */
    public CourseMovementsQuery performedBy(List<String> performers) {
        return new CourseMovementsQuery(page, size, from, to, resources, coinTypes, lifeTypes, itemTypes, studentIds,
                people(performers), grouping, match, coins);
    }

    // Who performed a movement is a person id: a UUID, kept in its canonical text, as the ledgers store it.
    private static Set<String> people(List<String> requestedBy) {
        Set<String> people = new LinkedHashSet<>();
        for (String value : nonNull(requestedBy)) {
            people.add(canonicalUuid(value == null ? "" : value.trim()).orElseThrow(() -> invalid(REQUESTED_BY)));
        }
        if (people.size() > MAX_STUDENTS) {
            throw new InvalidHistoryQueryException("Too many people in one request",
                    FieldErrorDetail.outOfRange(REQUESTED_BY, 1, MAX_STUDENTS));
        }
        return people;
    }

    /**
     * The same query, combining the resource and the type filters as the {@code match} parameter
     * asks.
     * @param value {@code any} for resource or type; null, blank or {@code all} for both
     * @return the query with that combination
     * @throws InvalidHistoryQueryException on any other value
     */
    public CourseMovementsQuery matching(String value) {
        MovementMatch parsed = value == null || value.isBlank() ? MovementMatch.ALL
                : parse(MovementMatch.class, value, MATCH);
        return new CourseMovementsQuery(page, size, from, to, resources, coinTypes, lifeTypes, itemTypes, studentIds,
                requestedBy, grouping, parsed, coins);
    }

    /**
     * The same query, for one student only: the own movements route fixes it from the platform
     * identity, never from a parameter.
     * @param studentId the external student identifier
     * @return the query for that student
     */
    public CourseMovementsQuery forStudent(String studentId) {
        return new CourseMovementsQuery(page, size, from, to, resources, coinTypes, lifeTypes, itemTypes,
                Set.of(studentId), requestedBy, grouping, match, coins);
    }

    /**
     * The same query, with the side and the bounds of the coins amount.
     * @param filter the coins filter; {@link CoinsAmountFilter#NONE} for none
     * @return the query with that filter
     */
    public CourseMovementsQuery withCoins(CoinsAmountFilter filter) {
        return new CourseMovementsQuery(page, size, from, to, resources, coinTypes, lifeTypes, itemTypes, studentIds,
                requestedBy, grouping, match, filter);
    }

    /**
     * Whether the ledger has to be read. With ALL: asked for (or no resource asked for) and, when
     * a movement type is asked for, with at least one type of its own. With ANY: asked for as a
     * resource, or with at least one type of its own, or nothing asked for at all. Either way, when
     * who performed it is asked for, only a ledger that records a person.
     * @param resource ledger
     * @return true when some of its movements can match
     */
    public boolean includes(MovementResource resource) {
        if (!requestedBy.isEmpty() && resource == MovementResource.ITEMS) {
            return false;
        }
        boolean typed = !coinTypes.isEmpty() || !lifeTypes.isEmpty() || !itemTypes.isEmpty();
        if (match == MovementMatch.ANY) {
            return resources.contains(resource) || !typesOf(resource).isEmpty() || resources.isEmpty() && !typed;
        }
        if (!resources.isEmpty() && !resources.contains(resource)) {
            return false;
        }
        return !typed || !typesOf(resource).isEmpty();
    }

    /**
     * Whether the movements of an included ledger are filtered by type. With ANY, a ledger asked
     * for as a resource lists every kind of its own, so its types do not narrow it.
     * @param resource ledger
     * @return true when the ledger's kinds are compared with the types asked for
     */
    public boolean filtersTypes(MovementResource resource) {
        if (typesOf(resource).isEmpty()) {
            return false;
        }
        return match == MovementMatch.ALL || !resources.contains(resource);
    }

    /**
     * Kinds asked for in one ledger.
     * @param resource ledger
     * @return the names, empty for every kind of that ledger
     */
    public Set<String> typesOf(MovementResource resource) {
        Set<? extends Enum<?>> types = switch (resource) {
            case COINS -> coinTypes;
            case LIVES -> lifeTypes;
            case ITEMS -> itemTypes;
        };
        Set<String> names = new LinkedHashSet<>();
        types.forEach(type -> names.add(type.name()));
        return names;
    }

    private static Optional<String> canonicalUuid(String value) {
        try {
            return Optional.of(UUID.fromString(value).toString());
        } catch (IllegalArgumentException malformed) {
            return Optional.empty();
        }
    }

    private static List<String> nonNull(List<String> values) {
        return values == null ? List.of() : values;
    }

    private static <E extends Enum<E>> E parse(Class<E> type, String value, String field) {
        String name = normalized(value, field);
        if (!isConstant(type, name)) {
            throw invalid(field);
        }
        return Enum.valueOf(type, name);
    }

    private static String normalized(String value, String field) {
        if (value == null || value.isBlank()) {
            throw invalid(field);
        }
        return value.trim().toUpperCase(Locale.ROOT);
    }

    private static <E extends Enum<E>> boolean isConstant(Class<E> type, String name) {
        for (E constant : type.getEnumConstants()) {
            if (constant.name().equals(name)) {
                return true;
            }
        }
        return false;
    }

    private static InvalidHistoryQueryException invalid(String field) {
        return new InvalidHistoryQueryException("Unknown or invalid value of " + field,
                FieldErrorDetail.of(field, FieldErrorCode.VALIDATION_INVALID_VALUE));
    }
}
