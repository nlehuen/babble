package org.babblelang.runtime.jvm;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Runtime-retained Babble nominal type ID emitted on compiled Babble classes and interfaces so
 * {@link ArraySupport#matchesBabbleArray} can verify element conformance without adding synthetic
 * fields to generated classes.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface BabbleTypeId {
    String value();
}
