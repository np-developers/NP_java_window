package com.npjava.core.jdk;

/** Thrown when no usable full JDK (with javac) can be located. The message lists everything that was tried. */
public final class JdkNotFoundException extends Exception {
    private static final long serialVersionUID = 1L;

    public JdkNotFoundException(String message) {
        super(message);
    }
}
