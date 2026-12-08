package ar.edu.utn.frc.tup.p4.dtos.accounts;

import java.time.Instant;

/** Validated-by-application Courses enrollment input, independent of Kafka. */
public record StudentEnrolledEvent(String eventId, String eventType, AccountKey key, String enrollmentId,
                                   String producer, String validationType, Instant enrolledAt) {
}
