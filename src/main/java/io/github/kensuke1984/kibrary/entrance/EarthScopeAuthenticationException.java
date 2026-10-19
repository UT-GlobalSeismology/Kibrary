package io.github.kensuke1984.kibrary.entrance;

import java.io.IOException;

/**
 * Exception thrown when authentication with EarthScope fails.
 * This is distinguished from other IOExceptions because such failures will not be solved by moving on to other requests.
 * <p>
 * The message must not include any secrets such as tokens or response bodies.
 *
 * @since 2026/10/19
 * @author AI by otsuru
 */
class EarthScopeAuthenticationException extends IOException {

    private static final long serialVersionUID = 1L;

    /**
     * @param message (String) Message describing the failure. Must not include secrets.
     */
    EarthScopeAuthenticationException(String message) {
        super(message);
    }

}
