package org.babblelang.analysis.interop;

import java.lang.reflect.AnnotatedType;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.Nullness;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.types.JavaInteropPort;

/**
 * {@link java.util.ServiceLoader} implementation of {@link JavaInteropPort} backed by {@link
 * AxiomRegistry} and {@link JavaNullability} ({@code BIP098-D1}).
 */
public final class InteropPortProvider implements JavaInteropPort.Provider {
    private static final JavaInteropPort PORT =
            new JavaInteropPort() {
                @Override
                public boolean violatesSupertypeEffects(Class<?> sub, Class<?> sup) {
                    return AxiomRegistry.current().violatesSupertypeEffects(sub, sup);
                }

                @Override
                public boolean violatesAnyCuratedSupertypeEffects(Class<?> sub) {
                    return AxiomRegistry.current().violatesAnyCuratedSupertypeEffects(sub);
                }

                @Override
                public boolean isBuiltinFunction(FunctionType fn) {
                    return AxiomRegistry.current().isBuiltinFunction(fn);
                }

                @Override
                public Nullness scanAnnotatedType(AnnotatedType annType) {
                    return JavaNullability.scanAnnotatedType(annType);
                }

                @Override
                public Nullness fieldNullness(Field field) {
                    return JavaNullability.fieldNullness(field);
                }

                @Override
                public Nullness returnNullness(Method method) {
                    return JavaNullability.returnNullness(method);
                }

                @Override
                public Nullness returnElementNullness(Method method) {
                    return JavaNullability.returnElementNullness(method);
                }

                @Override
                public IntBounds returnScalarBounds(Method method, PrimitiveKind returnKind) {
                    return JavaNullability.returnScalarBounds(method, returnKind);
                }

                @Override
                public Nullness parameterNullness(Executable exec, int index) {
                    return JavaNullability.parameterNullness(exec, index);
                }

                @Override
                public Nullness parameterElementNullness(Executable exec, int index) {
                    return JavaNullability.parameterElementNullness(exec, index);
                }

                @Override
                public IntBounds parameterScalarBounds(
                        Executable exec, int index, PrimitiveKind paramKind) {
                    return JavaNullability.parameterScalarBounds(exec, index, paramKind);
                }

                @Override
                public boolean isNullMarked(Executable exec) {
                    return JavaNullability.isNullMarked(exec);
                }

                @Override
                public boolean isNullMarkedClass(Class<?> cls) {
                    return JavaNullability.isNullMarkedClass(cls);
                }
            };

    @Override
    public JavaInteropPort createPort() {
        return PORT;
    }
}
