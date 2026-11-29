package org.babblelang.runtime;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a production method or constructor that only tests call. {@code
 * ArchitectureBoundaryTestCase} fails when production code calls one, other than from another
 * {@code @TestOnly} member, so the mark can't go stale. The batest-coverage skill's {@code
 * dead_code.py} keeps marked members as entry points, so they aren't reported as dead code.
 *
 * <p>Kept in the class files but not at run time ({@link RetentionPolicy#CLASS}). It lives in the
 * runtime package so that runtime classes can use it without crossing the runtime boundary.
 */
@Documented
@Retention(RetentionPolicy.CLASS)
@Target({ElementType.METHOD, ElementType.CONSTRUCTOR})
public @interface TestOnly {}
