package org.babblelang.runtime.jvm.natives;

import org.babblelang.common.CallSite;
import org.babblelang.runtime.jvm.BabbleException;
import org.babblelang.runtime.jvm.Callable;
import org.babblelang.runtime.jvm.ScriptRuntime;

public class AssertFunction implements Callable {
    @Override
    public Object call(ScriptRuntime rt, Object[] args, String[] names, CallSite site) {
        if (args.length == 0) {
            throw new BabbleException("assert() called without parameters");
        }
        if (args.length > 2) {
            throw new BabbleException("assert() called with too many parameters");
        }
        Object test = args[0];
        String message =
                args.length > 1
                                && args[1] != null
                                && args[1] != org.babblelang.runtime.jvm.Arguments.MISSING
                        ? String.valueOf(args[1])
                        : null;
        if (!(test instanceof Boolean bool)) {
            throw new BabbleException(
                    "Expression "
                            + site.argTexts()[0]
                            + ": asserts don't rely on truth values, please make sure that the test has a boolean result");
        }
        if (!bool) {
            fail(
                    message != null
                            ? message
                            : "Assertion failed at line "
                                    + site.line()
                                    + ": "
                                    + site.argTexts()[0]);
        }
        return true;
    }

    // A failing assert throws unconditionally: relying on the Java "assert" statement
    // made this a no-op whenever the host JVM ran without -ea, which is the default.
    protected void fail(String message) {
        throw new BabbleException(message);
    }
}
