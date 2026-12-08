package ar.edu.utn.frc.tup.p4.services.accounts.ports;

/** Person 8 owns the durable event record. This claim joins the caller's transaction. */
public interface AccountEventClaimPort {
    /** @return true if this event was newly claimed, false if already committed earlier */
    boolean claim(String eventId, String eventType, String sourceService);
}
