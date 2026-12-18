package net.leaderos.auth.shared.update;

/**
 * A release source answered, but not with something the update checker accepts.
 */
public final class UpdateCheckException extends Exception {

    public UpdateCheckException(String message) {
        super(message, null, false, false);
    }
}
