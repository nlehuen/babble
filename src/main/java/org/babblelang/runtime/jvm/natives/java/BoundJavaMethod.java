package org.babblelang.runtime.jvm.natives.java;

import org.babblelang.common.CallSite;
import org.babblelang.runtime.jvm.Callable;
import org.babblelang.runtime.jvm.ScriptRuntime;

public class BoundJavaMethod implements Callable {
    final JavaMethod method;
    final Object thiz;

    BoundJavaMethod(JavaMethod method, Object thiz) {
        this.method = method;
        this.thiz = thiz;
    }

    @Override
    public Object call(ScriptRuntime rt, Object[] args, String[] names, CallSite site) {
        return method.invoke(thiz, args, rt);
    }
}
