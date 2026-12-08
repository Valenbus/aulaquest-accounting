package ar.edu.utn.frc.tup.p4.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerEntryDraft;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerWriteService;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountHandle;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;

/**
 * Makes a mocked LedgerWriteService post the way the real one does: the entry is built from the
 * draft and the account's balance moves by its amount (by the net, for postReversal). The writer's own checks live in
 * LedgerWriteServiceTest; here only the caller's decisions matter.
 */
final class LedgerPostingStub {

    private LedgerPostingStub() {
    }

    /**
     * Stubs post and postReversal on the mock and collects every draft they receive, in order.
     * @param writer mocked writer
     * @return the drafts posted, filled as the test runs
     */
    static List<LedgerEntryDraft> postsLikeTheWriter(LedgerWriteService writer) {
        List<LedgerEntryDraft> posted = new ArrayList<>();
        lenient().when(writer.post(any(), any())).thenAnswer(call -> {
            CoinsAccountHandle account = call.getArgument(0);
            LedgerEntryDraft draft = call.getArgument(1);
            posted.add(draft);
            account.moveBalance(draft.amount());
            return entryOf(draft);
        });
        // postReversal moves the balance once, by the net of its drafts.
        lenient().when(writer.postReversal(any(), any())).thenAnswer(call -> {
            CoinsAccountHandle account = call.getArgument(0);
            List<LedgerEntryDraft> drafts = call.getArgument(1);
            posted.addAll(drafts);
            account.moveBalance(drafts.stream().map(LedgerEntryDraft::amount).reduce(BigDecimal.ZERO,
                    BigDecimal::add));
            return drafts.stream().map(LedgerPostingStub::entryOf).toList();
        });
        return posted;
    }

    private static CoinsLedgerEntryEntity entryOf(LedgerEntryDraft draft) {
        return CoinsLedgerEntryEntity.record(draft.ledgerEntryId(), draft.accountId(), draft.amount(),
                draft.balanceAfter(), draft.movementType(), draft.sourceReferenceId(), draft.reversionOfId(),
                draft.performedByActorId(), draft.performedByActorRole(), draft.description(),
                draft.createdUser(), draft.resultRevision());
    }
}
