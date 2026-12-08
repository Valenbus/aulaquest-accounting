package ar.edu.utn.frc.tup.p4.services.impl.coinholds;

/** What a value that Backoffice reports did to the hold parameter in force. */
public enum HoldParameterUpdate {
    /** The value changed. */
    UPDATED,
    /** The value was already the one in force. */
    UNCHANGED,
    /** The value breaks the rules of the catalog; the previous one stays. */
    REJECTED
}
