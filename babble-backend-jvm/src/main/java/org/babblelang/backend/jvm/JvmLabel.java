package org.babblelang.backend.jvm;

/**
 * Symbolic branch/range label owned by a single {@link JvmCodeWriter} and materialized to a JDK 25
 * {@link java.lang.classfile.Label} during {@link JvmClassBuilder#toByteArray()} ({@code BIP018}).
 */
final class JvmLabel {
    int id = -1;
}
