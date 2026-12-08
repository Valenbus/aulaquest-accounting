package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.ActiveCoinHoldView;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.ActiveCoinHoldsResponse;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldStatusResponse;
import ar.edu.utn.frc.tup.p4.dtos.coins.ActorIdentity;
import ar.edu.utn.frc.tup.p4.entity.coinholds.CoinHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrder;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOwner;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldPurchaseReference;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldReleaseReason;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldStatus;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotYetProvisionedException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.HoldNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.HistoryAccessDeniedException;
import ar.edu.utn.frc.tup.p4.repositories.coinholds.CoinHoldRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsIdentityProvider;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.CoinHoldQueryServiceImpl;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Mapping of coin holds to the lookup and to the active-holds responses. */
class CoinHoldQueryServiceImplTest {
    private static final String USER = "11111111-1111-1111-1111-111111111111";
    private static final Instant EXPIRES = Instant.parse("2026-10-03T18:30:00Z");

    private static final String STUDENT = "stu-1";
    private static final String OTHER_STUDENT = "stu-2";
    private static final String COURSE = "course-1";
    private static final String ADMIN = "admin-1";
    private static final String ORGANIZATION = "77777777-7777-4777-8777-777777777777";
    private static final String ORDER = "55555555-5555-4555-8555-555555555555";
    private static final UUID HOLD_ACCOUNT = UUID.fromString("66666666-6666-4666-8666-666666666666");

    private final CoinHoldRepository holds = mock(CoinHoldRepository.class);
    private final CoinsIdentityProvider identity = mock(CoinsIdentityProvider.class);
    private final AccountAccessService accounts = mock(AccountAccessService.class);
    private final CoinHoldQueryServiceImpl service =
            new CoinHoldQueryServiceImpl(holds, identity, accounts, new AuditLogger());

    @BeforeEach
    void everyAccountIsOfTheCallersOrganization() {
        // Every hold of these tests belongs to HOLD_ACCOUNT, of the caller's organization.
        StudentAccount owner = mock(StudentAccount.class);
        when(owner.getAccountId()).thenReturn(HOLD_ACCOUNT);
        when(owner.getOrganizationId()).thenReturn(ORGANIZATION);
        when(accounts.findOptionalByKey(any())).thenReturn(Optional.of(owner));
    }

    @Test
    void theHoldCarriesItsOwnerAndWhatMarketSold() {
        CoinHoldEntity hold = CoinHoldEntity.create(new HoldOwner(HOLD_ACCOUNT, STUDENT, COURSE),
                new HoldOrder(ORDER, HoldOrderType.DIRECT_PURCHASE, new BigDecimal("40.00"),
                        new HoldPurchaseReference("1234", 50)), EXPIRES, USER);
        when(holds.findById(hold.getId())).thenReturn(Optional.of(hold));

        CoinHoldStatusResponse response = service.getHold(hold.getId());

        assertEquals(ORGANIZATION, response.organizationId());
        assertEquals(STUDENT, response.studentId());
        assertEquals(COURSE, response.courseId());
        assertEquals("1234", response.offerId());
        assertEquals(50, response.creditsQuantity());
    }

    @Test
    void aHoldWithoutPurchaseDataHasNullOfferAndCredits() {
        CoinHoldEntity hold = pending();
        when(holds.findById(hold.getId())).thenReturn(Optional.of(hold));

        CoinHoldStatusResponse response = service.getHold(hold.getId());

        assertNull(response.offerId());
        assertNull(response.creditsQuantity());
    }

    @Test
    void theHoldOfAnOrderIsFoundByStudentCohortAndOrder() {
        UUID accountId = UUID.randomUUID();
        StudentAccount account = mock(StudentAccount.class);
        when(account.getAccountId()).thenReturn(accountId);
        when(account.getOrganizationId()).thenReturn(ORGANIZATION);
        when(accounts.findOptionalByKey(new AccountKey(STUDENT, COURSE))).thenReturn(Optional.of(account));
        CoinHoldEntity hold = pending(ORDER, HoldOrderType.DIRECT_PURCHASE, "40.00");
        hold.release(HoldReleaseReason.TTL_EXPIRED, USER);
        when(holds.findByAccountAndOrder(accountId, ORDER)).thenReturn(Optional.of(hold));

        CoinHoldStatusResponse response = service.getHoldByOrder(STUDENT, COURSE, ORDER);

        assertEquals(hold.getId(), response.holdId());
        assertEquals(HoldStatus.RELEASED, response.status());
        assertEquals(HoldReleaseReason.TTL_EXPIRED, response.releaseReason());
        assertEquals(ORGANIZATION, response.organizationId());
    }

    @Test
    void anOrderWithoutHoldIsNotFound() {
        accountFound(STUDENT, UUID.randomUUID());

        HoldNotFoundException error = assertThrows(HoldNotFoundException.class,
                () -> service.getHoldByOrder(STUDENT, COURSE, ORDER));
        assertNull(error.getHoldId());
    }

    @Test
    void anOrderOfAMissingOrForeignAccountIsNotFound() {
        // The account lookup only sees the current organization: a foreign one is empty.
        when(accounts.findOptionalByKey(new AccountKey(STUDENT, COURSE))).thenReturn(Optional.empty());

        assertThrows(HoldNotFoundException.class, () -> service.getHoldByOrder(STUDENT, COURSE, ORDER));
        verifyNoInteractions(holds);
    }

    @Test
    void aHoldOfAnAccountOfAnotherOrganizationIsNotFound() {
        CoinHoldEntity hold = pending();
        when(holds.findById(hold.getId())).thenReturn(Optional.of(hold));
        // The account lookup only sees the current organization: a foreign one is empty.
        when(accounts.findOptionalByKey(new AccountKey("stu-1", "course-1"))).thenReturn(Optional.empty());

        assertThrows(HoldNotFoundException.class, () -> service.getHold(hold.getId()));
        verify(accounts, never()).findById(any());
    }

    @Test
    void aHoldWhoseKeyNowPointsToAnotherAccountIsNotFound() {
        CoinHoldEntity hold = pending();
        when(holds.findById(hold.getId())).thenReturn(Optional.of(hold));
        StudentAccount other = mock(StudentAccount.class);
        when(other.getAccountId()).thenReturn(UUID.randomUUID());
        when(accounts.findOptionalByKey(new AccountKey("stu-1", "course-1"))).thenReturn(Optional.of(other));

        assertThrows(HoldNotFoundException.class, () -> service.getHold(hold.getId()));
    }

    @Test
    void aPendingHoldCarriesItsOrderAmountAndExpiration() {
        CoinHoldEntity hold = pending();
        when(holds.findById(hold.getId())).thenReturn(Optional.of(hold));

        CoinHoldStatusResponse response = service.getHold(hold.getId());

        assertEquals(hold.getId(), response.holdId());
        assertEquals("ord-77", response.orderId());
        assertEquals(HoldOrderType.AUCTION_BID, response.orderType());
        assertEquals(new BigDecimal("150.50"), response.amount());
        assertEquals(HoldStatus.PENDING, response.status());
        assertEquals(EXPIRES, response.expiresAt());
        assertNull(response.releaseReason());
    }

    @Test
    void aCommittedHoldHasNoReleaseReason() {
        CoinHoldEntity hold = pending();
        hold.commit(USER);
        when(holds.findById(hold.getId())).thenReturn(Optional.of(hold));

        CoinHoldStatusResponse response = service.getHold(hold.getId());

        assertEquals(HoldStatus.COMMITTED, response.status());
        assertNull(response.releaseReason());
    }

    @Test
    void aReleasedHoldCarriesItsReleaseReason() {
        CoinHoldEntity hold = pending();
        hold.release(HoldReleaseReason.AUCTION_LOST, USER);
        when(holds.findById(hold.getId())).thenReturn(Optional.of(hold));

        CoinHoldStatusResponse response = service.getHold(hold.getId());

        assertEquals(HoldStatus.RELEASED, response.status());
        assertEquals(HoldReleaseReason.AUCTION_LOST, response.releaseReason());
    }

    @Test
    void aMissingHoldIsNotFound() {
        UUID missing = UUID.fromString("22222222-2222-2222-2222-222222222222");
        when(holds.findById(missing)).thenReturn(Optional.empty());

        HoldNotFoundException error = assertThrows(HoldNotFoundException.class, () -> service.getHold(missing));
        assertEquals(missing, error.getHoldId());
    }

    @Test
    void aStudentSeesTheirPendingHoldsInTheRepositoryOrder() {
        UUID accountId = UUID.randomUUID();
        actingAs(STUDENT, "STUDENT");
        accountFound(STUDENT, accountId);
        CoinHoldEntity first = pending("ord-1", HoldOrderType.DIRECT_PURCHASE, "10.00");
        CoinHoldEntity second = pending("ord-2", HoldOrderType.AUCTION_BID, "250.50");
        when(holds.findPendingByAccount(accountId)).thenReturn(List.of(first, second));

        ActiveCoinHoldsResponse response = service.getMyActiveHolds(COURSE);

        assertEquals(List.of(view(first), view(second)), response.activeHolds());
    }

    @Test
    void theStudentComesFromTheIdentity() {
        actingAs(STUDENT, "STUDENT");
        accountFound(STUDENT, UUID.randomUUID());

        service.getMyActiveHolds(COURSE);

        verify(accounts).findOptionalByKey(new AccountKey(STUDENT, COURSE));
        verify(accounts, never()).findOptionalByKey(new AccountKey(OTHER_STUDENT, COURSE));
    }

    @Test
    void aStudentWithoutAccountIsNotYetProvisioned() {
        actingAs(STUDENT, "STUDENT");
        when(accounts.findOptionalByKey(new AccountKey(STUDENT, COURSE))).thenReturn(Optional.empty());

        // Same answer as GET /me: the enrollment event may not have created the account yet.
        assertThrows(AccountNotYetProvisionedException.class, () -> service.getMyActiveHolds(COURSE));
        verifyNoInteractions(holds);
    }

    @Test
    void anAdminReadsAnyStudentAndLeavesAnAuditLine() {
        UUID accountId = UUID.randomUUID();
        actingAs(ADMIN, "ADMIN");
        accountFound(OTHER_STUDENT, accountId);
        CoinHoldEntity hold = pending("ord-9", HoldOrderType.AUCTION_BID, "99.99");
        when(holds.findPendingByAccount(accountId)).thenReturn(List.of(hold));

        ActiveCoinHoldsResponse response;
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            response = service.getActiveHolds(OTHER_STUDENT, COURSE);
            assertEquals(1, audit.lines("COIN_HOLDS_QUERY").size());
            Map<String, String> fields = AuditLogCapture.fields(audit.lines("COIN_HOLDS_QUERY").get(0));
            assertEquals("USER", fields.get("actorType"));
            assertEquals(ADMIN, fields.get("actor"));
            assertEquals("ADMIN", fields.get("role"));
            assertEquals(accountId.toString(), fields.get("accountId"));
            assertEquals("SUCCESS", fields.get("result"));
            assertEquals(OTHER_STUDENT, fields.get("studentId"));
            assertEquals(COURSE, fields.get("courseId"));
            assertEquals("1", fields.get("activeHolds"));
        }
        assertEquals(List.of(view(hold)), response.activeHolds());
    }

    @Test
    void anAdminQueryWithoutAccountIsNotFoundAndAuditedAsRejected() {
        actingAs(ADMIN, "ADMIN");
        when(accounts.findOptionalByKey(new AccountKey(OTHER_STUDENT, COURSE))).thenReturn(Optional.empty());

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            // A mistyped studentId must not look like a student without holds.
            assertThrows(AccountNotFoundException.class, () -> service.getActiveHolds(OTHER_STUDENT, COURSE));
            assertEquals(1, audit.lines("COIN_HOLDS_QUERY").size());
            Map<String, String> fields = AuditLogCapture.fields(audit.lines("COIN_HOLDS_QUERY").get(0));
            assertEquals("REJECTED", fields.get("result"));
            assertEquals("ACCOUNT_NOT_FOUND", fields.get("reason"));
            assertEquals("-", fields.get("accountId"));
            assertEquals(OTHER_STUDENT, fields.get("studentId"));
        }
        verifyNoInteractions(holds);
    }

    @Test
    void anotherStudentsHoldsStayForAnAdminWhateverThePermission() {
        // P1 of docs/identity-adoption-plan.md: the permission does not tell own from another's.
        actingAs(STUDENT, "STUDENT");

        assertThrows(HistoryAccessDeniedException.class, () -> service.getActiveHolds(OTHER_STUDENT, COURSE));
        verify(accounts, never()).findOptionalByKey(any());
    }

    private void actingAs(String subject, String role) {
        when(identity.currentActor()).thenReturn(new ActorIdentity(subject, Set.of(role)));
    }

    private void accountFound(String student, UUID accountId) {
        StudentAccount account = mock(StudentAccount.class);
        when(account.getAccountId()).thenReturn(accountId);
        when(accounts.findOptionalByKey(new AccountKey(student, COURSE))).thenReturn(Optional.of(account));
    }

    private static ActiveCoinHoldView view(CoinHoldEntity hold) {
        return new ActiveCoinHoldView(hold.getId(), hold.getOrderId(), hold.getOrderType(), hold.getAmount(),
                hold.getExpiresAt());
    }

    private static CoinHoldEntity pending(String orderId, HoldOrderType type, String amount) {
        return CoinHoldEntity.create(new HoldOwner(HOLD_ACCOUNT, STUDENT, COURSE),
                new HoldOrder(orderId, type, new BigDecimal(amount)), EXPIRES, USER);
    }

    private static CoinHoldEntity pending() {
        return CoinHoldEntity.create(new HoldOwner(HOLD_ACCOUNT, "stu-1", "course-1"),
                new HoldOrder("ord-77", HoldOrderType.AUCTION_BID, new BigDecimal("150.50")), EXPIRES, USER);
    }
}
