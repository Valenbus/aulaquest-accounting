package ar.edu.utn.frc.tup.p4.services.impl.lives;

import ar.edu.utn.frc.tup.p4.dtos.accounts.LifeParameters;
import ar.edu.utn.frc.tup.p4.entity.lives.LifeMovementType;
import ar.edu.utn.frc.tup.p4.exceptions.lives.LivesAlreadyInitializedException;
import ar.edu.utn.frc.tup.p4.repositories.lives.LivesLedgerRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.InitialLivesPort;
import ar.edu.utn.frc.tup.p4.services.lives.LivesLedgerWriteService;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Implementacion de Persona 3 del puerto de vidas iniciales de Persona 1
 * (Entrega A). Se une a la transaccion del alta: fija currentLives una sola vez
 * desde cero y registra INITIAL_CREDIT con su LIFE_CREDITED. No persiste el
 * handle: el alta llama a saveLocked despues. Cualquier fallo se propaga y
 * revierte toda la creacion de la cuenta.
 */
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.lives.writer.enabled", havingValue = "true", matchIfMissing = false)
public class InitialLivesAdapter implements InitialLivesPort {

    /** Ledger de vidas, para la verificacion previa de doble inicializacion. */
    private final LivesLedgerRepository ledgerRepository;
    /** Escritor que registra el asiento y su evento. */
    private final LivesLedgerWriteService livesLedgerWriteService;

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void initialize(StudentAccount newAccount, LifeParameters parameters, String enrollmentReference) {
        if (newAccount == null || parameters == null) {
            throw new IllegalArgumentException("Account and PAR-12 snapshot are required to initialize lives");
        }
        // Una cuenta vieja que volvio a cero no es una cuenta nueva: la garantia real
        // contra un segundo INITIAL_CREDIT es el indice unico de la tabla.
        if (newAccount.getCurrentLives() != 0 || newAccount.getReservedLives() != 0
                || newAccount.getTotalLivesLost() != 0
                || ledgerRepository.existsInitialCredit(newAccount.getAccountId())) {
            throw new LivesAlreadyInitializedException(newAccount.getAccountId());
        }
        // Nunca se trunca: LifeParameters rechaza initialLives > maxLives.
        int initialLives = newAccount.creditLives(parameters.initialLives(), parameters.maxLives());
        livesLedgerWriteService.recordCreditEntry(newAccount.getAccountId(), initialLives, initialLives,
                LifeMovementType.INITIAL_CREDIT, enrollmentReference, SystemActor.systemUserId());
    }
}
