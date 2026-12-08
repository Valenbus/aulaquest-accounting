package ar.edu.utn.frc.tup.p4.dtos.challenges;

import lombok.NoArgsConstructor;
import tools.jackson.databind.DeserializationContext;

/**
 * Like {@link StrictBooleanDeserializer} but an explicit JSON {@code null} is
 * also rejected, so the request ends in 400. Only for a field that may be
 * absent yet never {@code null} (Motor omits it, it does not send null).
 */
@NoArgsConstructor
public class OptionalStrictBooleanDeserializer extends StrictBooleanDeserializer {

    /**
     * Called when the property is missing from the body: absent is not an
     * explicit {@code null}, so it stays {@code null} without failing.
     * @param context the deserialization context
     * @return always {@code null}
     */
    @Override
    public Object getAbsentValue(DeserializationContext context) {
        return null;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Boolean getNullValue(DeserializationContext context) {
        return context.reportInputMismatch(Boolean.class, "null is not a boolean");
    }
}
