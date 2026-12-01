package org.babblelang.runtime.jvm;

import org.babblelang.common.CallSite;

/**
 * The constructor of a class: binds the arguments and runs the class body for a new instance.
 * Interpreted, or a static method of a compiled script class.
 */
@FunctionalInterface
public interface ClassBody {
    Object construct(
            BabbleClass babbleClass,
            Object instance,
            ScriptRuntime rt,
            Object[] args,
            String[] names,
            CallSite site);
}
