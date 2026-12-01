package org.babblelang.runtime.jvm.natives;

import org.babblelang.common.CallSite;
import org.babblelang.runtime.jvm.BabbleException;
import org.babblelang.runtime.jvm.Callable;
import org.babblelang.runtime.jvm.ScriptRuntime;

/** Zero-cost identity built-in used for {@code move(x)} and {@code freeze(x)} (BIP007-I2). */
public class IdentityFunction implements Callable {
    private final String name;

    public IdentityFunction(String name) {
        this.name = name;
    }

    @Override
    public Object call(ScriptRuntime rt, Object[] args, String[] names, CallSite site) {
        if (args.length != 1) {
            throw new BabbleException(name + "() takes 1 argument, " + args.length + " given");
        }
        return args[0];
    }
}
