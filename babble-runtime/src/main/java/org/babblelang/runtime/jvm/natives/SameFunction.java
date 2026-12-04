package org.babblelang.runtime.jvm.natives;

import org.babblelang.common.CallSite;
import org.babblelang.runtime.jvm.BabbleException;
import org.babblelang.runtime.jvm.Callable;
import org.babblelang.runtime.jvm.ScriptRuntime;
import org.babblelang.runtime.jvm.Values;

/**
 * {@code same(a, b)}: reference identity (returning {@code true} immediately for equal references),
 * with value-based semantics for numbers, booleans, characters, strings, ranges, and Babble {@code
 * record}s (recursively comparing fields with {@code same}).
 */
public class SameFunction implements Callable {
    @Override
    public Object call(ScriptRuntime rt, Object[] args, String[] names, CallSite site) {
        if (args.length != 2) {
            throw new BabbleException("same() takes 2 arguments, " + args.length + " given");
        }
        return Values.same(args[0], args[1]);
    }
}
