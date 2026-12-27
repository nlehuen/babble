package org.babblelang.analysis.types;

import java.lang.reflect.AnnotatedType;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ServiceLoader;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.Nullness;
import org.babblelang.analysis.model.PrimitiveKind;

/**
 * Dependency-inversion port through which pure type and signature algebra in {@code
 * org.babblelang.analysis.types} queries curated Java interop traits and bytecode nullability
 * without introducing a package edge into {@code org.babblelang.analysis.interop} ({@code
 * BIP098-D1}).
 */
public interface JavaInteropPort {

    /** {@link ServiceLoader} registration interface implemented by {@code analysis.interop}. */
    interface Provider {
        JavaInteropPort createPort();
    }

    final class Holder {
        private static volatile JavaInteropPort instance;

        private Holder() {}

        static JavaInteropPort current() {
            JavaInteropPort cur = instance;
            if (cur != null) {
                return cur;
            }
            synchronized (Holder.class) {
                cur = instance;
                if (cur != null) {
                    return cur;
                }
                ClassLoader cl = JavaInteropPort.class.getClassLoader();
                for (Provider provider : ServiceLoader.load(Provider.class, cl)) {
                    cur = provider.createPort();
                    instance = cur;
                    return cur;
                }
                throw new IllegalStateException(
                        "Missing JavaInteropPort.Provider service registration");
            }
        }
    }

    static JavaInteropPort current() {
        return Holder.current();
    }

    boolean violatesSupertypeEffects(Class<?> sub, Class<?> sup);

    boolean violatesAnyCuratedSupertypeEffects(Class<?> sub);

    boolean isBuiltinFunction(FunctionType fn);

    Nullness scanAnnotatedType(AnnotatedType annType);

    Nullness fieldNullness(Field field);

    Nullness returnNullness(Method method);

    Nullness returnElementNullness(Method method);

    IntBounds returnScalarBounds(Method method, PrimitiveKind returnKind);

    Nullness parameterNullness(Executable exec, int index);

    Nullness parameterElementNullness(Executable exec, int index);

    IntBounds parameterScalarBounds(Executable exec, int index, PrimitiveKind paramKind);

    boolean isNullMarked(Executable exec);

    boolean isNullMarkedClass(Class<?> cls);
}
