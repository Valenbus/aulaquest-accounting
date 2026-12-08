package ar.edu.utn.frc.tup.p4.dtos.coins;

import java.util.EnumSet;
import java.util.Set;

/** Why coins are moved by hand: a predefined concept, or OTHER with a text. */
public enum CoinGrantConcept {
    /** Coins given when the course starts. */
    WELCOME_PACKAGE("Paquete de bienvenida", CoinGrantOperation.CREDIT),
    /** Taking part in a class. */
    CLASS_PARTICIPATION("Participación en clase", CoinGrantOperation.CREDIT),
    /** Work done during a class. */
    CLASS_WORK("Trabajo en clase", CoinGrantOperation.CREDIT),
    /** A weekly quiz. */
    WEEKLY_QUIZ("Cuestionario semanal", CoinGrantOperation.CREDIT),
    /** A practical assignment. */
    PRACTICAL_WORK("Trabajo práctico", CoinGrantOperation.CREDIT),
    /** A passed midterm. */
    MIDTERM_PASSED("Parcial aprobado", CoinGrantOperation.CREDIT),
    /** A passed retake. */
    RETAKE_PASSED("Recuperatorio aprobado", CoinGrantOperation.CREDIT),
    /** A group project. */
    GROUP_PROJECT("Proyecto grupal", CoinGrantOperation.CREDIT),
    /** Helping other students. */
    PEER_HELP("Ayuda a compañeros", CoinGrantOperation.CREDIT),
    /** Outstanding attendance. */
    ATTENDANCE("Asistencia destacada", CoinGrantOperation.CREDIT),
    /** A special recognition. */
    SPECIAL_RECOGNITION("Reconocimiento especial", CoinGrantOperation.CREDIT),
    /** Making up for an error that harmed the student. */
    ERROR_COMPENSATION("Compensación por un error", CoinGrantOperation.CREDIT),
    /** Correcting coins given by mistake. */
    CREDIT_CORRECTION("Corrección de una acreditación", CoinGrantOperation.DEBIT),
    /** A late submission. */
    LATE_SUBMISSION("Entrega fuera de término", CoinGrantOperation.DEBIT),
    /** Breaking the rules of the course. */
    RULES_BREACH("Incumplimiento de las normas de la cursada", CoinGrantOperation.DEBIT),
    /** None of the above: the person writes the reason. */
    OTHER("Otro motivo", CoinGrantOperation.CREDIT, CoinGrantOperation.DEBIT);

    /** Text of the concept, in the ledger as written. */
    private final String text;
    /** Operations it may go with. */
    private final Set<CoinGrantOperation> allowed;

    CoinGrantConcept(String label, CoinGrantOperation first, CoinGrantOperation... rest) {
        this.text = label;
        this.allowed = EnumSet.of(first, rest);
    }

    /**
     * Text of the concept.
     * @return the label
     */
    public String label() {
        return text;
    }

    /**
     * Operations the concept may go with.
     * @return a copy, in their order
     */
    public Set<CoinGrantOperation> operations() {
        return EnumSet.copyOf(allowed);
    }

    /**
     * Whether the concept may go with an operation.
     * @param operation CREDIT or DEBIT
     * @return true when it may
     */
    public boolean admits(CoinGrantOperation operation) {
        return allowed.contains(operation);
    }

    /**
     * Whether the person has to write the reason.
     * @return true only for OTHER
     */
    public boolean requiresReason() {
        return this == OTHER;
    }
}
