package ar.edu.utn.frc.tup.p4.dtos.accounts;

import java.time.Instant;

/** Validated-by-application Courses unenrollment input, independent of Kafka. */
public record StudentUnenrolledEvent(String eventId, String eventType, AccountKey key, String enrollmentId,
                                     String producer, Instant unenrolledAt) {
}
