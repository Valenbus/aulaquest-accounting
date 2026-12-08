package ar.edu.utn.frc.tup.p4.dtos.coins;

import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

/**
 * One validated and authorized operation, ready to write.
 * @param grantId id of the operation
 * @param courseId cohort of the operation
 * @param operation CREDIT or DEBIT
 * @param amount amount per student, positive, scale 2
 * @param reason why
 * @param target how the recipients are chosen
 * @param studentIds canonical recipients, empty with ALL_ACTIVE
 * @param actorId person who decided it, a UUID from the verified identity
 * @param actorRole role that person acts with
 */
@SuppressWarnings("PMD.CommentSize") // one @param per component
public record CoinGrantCommand(UUID grantId, String courseId, CoinGrantOperation operation, BigDecimal amount,
                               String reason, CoinGrantTarget target, List<String> studentIds, UUID actorId,
                               ActorRole actorRole) {

    /**
     * Identifies what was asked, to tell a retry from a reused id. The recipients are sorted: the
     * same students in another order are the same operation. The actor stays out, so a retry
     * by another person of the same staff answers the same result instead of a conflict.
     * @return SHA-256 of the request, in hexadecimal
     */
    public String fingerprint() {
        String canonical = String.join("\n", courseId, operation.name(), amount.toPlainString(), target.name(),
                String.join(",", studentIds.stream().sorted().toList()), reason);
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is mandatory in every JVM", exception);
        }
    }
}
