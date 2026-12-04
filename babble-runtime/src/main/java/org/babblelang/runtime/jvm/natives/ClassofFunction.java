package org.babblelang.runtime.jvm.natives;

import org.babblelang.common.CallSite;
import org.babblelang.runtime.jvm.BabbleClass;
import org.babblelang.runtime.jvm.BabbleException;
import org.babblelang.runtime.jvm.BabbleInterface;
import org.babblelang.runtime.jvm.BabbleObjects;
import org.babblelang.runtime.jvm.Callable;
import org.babblelang.runtime.jvm.JavaValue;
import org.babblelang.runtime.jvm.ScriptRuntime;
import org.babblelang.runtime.jvm.natives.java.JavaClass;
import org.babblelang.runtime.jvm.natives.java.JavaPackage;

/**
 * {@code classof(v)}: the class value that created a Babble instance, or the Java class of a Java
 * value. It is not privileged: private statics stay with the static block.
 */
public class ClassofFunction implements Callable {
    @Override
    public Object call(ScriptRuntime rt, Object[] args, String[] names, CallSite site) {
        if (args.length != 1) {
            throw new BabbleException("classof() takes 1 argument, " + args.length + " given");
        }
        Object value = args[0];
        if (value == null) {
            return null;
        }
        BabbleClass cls = BabbleObjects.babbleClass(value);
        if (cls != null) {
            return cls;
        }
        if (value instanceof JavaValue wrapper) {
            return JavaClass.of(wrapper.javaValue().getClass());
        }
        // These have no class: their representation differs between modes.
        if (value instanceof BabbleClass || value instanceof JavaClass) {
            throw new BabbleException("classof: a class has no class");
        }
        if (value instanceof BabbleInterface) {
            throw new BabbleException("classof: an interface has no class");
        }
        if (value instanceof JavaPackage) {
            throw new BabbleException("classof: a package has no class");
        }
        if (value instanceof Callable) {
            throw new BabbleException("classof: a function has no class");
        }
        return JavaClass.of(value.getClass());
    }
}
