package org.babblelang.runtime.jvm;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks compiler-generated public JVM members (such as default {@code equals}, {@code hashCode},
 * {@code toString}, and boilerplate constructors on compiled Babble classes) that must remain
 * non-synthetic for Java interoperability.
 *
 * <p>Kept in class files ({@link RetentionPolicy#CLASS}) and invisible at run time, so it incurs no
 * runtime cost and is not required on the runtime class path of AOT jars. Because its simple name
 * contains {@code Generated}, JaCoCo (0.8.2+) automatically excludes annotated members from
 * coverage metrics.
 */
@Documented
@Retention(RetentionPolicy.CLASS)
@Target({ElementType.TYPE, ElementType.METHOD, ElementType.CONSTRUCTOR})
public @interface BabbleGenerated {}
