package ar.edu.utn.frc.tup.p4.dtos.accounts;

import java.time.Instant;

/** Transport-independent Courses archive request. */
public record CourseCohortArchivedEvent(String eventId, String eventType, String courseCohortId,
                                        String producer, Instant archivedAt) {
}
