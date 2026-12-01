package org.babblelang.runtime.jvm;

public class BabbleException extends RuntimeException {

    public BabbleException(String message) {
        super(message);
    }

    public BabbleException(String message, Throwable cause) {
        super(message, cause);
    }

    public BabbleException(Throwable cause) {
        super(cause);
    }
}
