package org.babblelang.analysis;

import java.util.Map;
import org.babblelang.analysis.interop.AxiomData;
import org.babblelang.analysis.interop.AxiomRegistry;
import org.babblelang.analysis.model.Type;

/**
 * {@link java.util.ServiceLoader} bridge supplying {@link BuiltinAxioms}'s AST-based {@code .ba}
 * axiom parser to the AST-free {@link AxiomRegistry} ({@code BIP098-D3}).
 */
public final class BuiltinAxiomLoaderProvider implements AxiomRegistry.LoaderProvider {
    static final AxiomRegistry.SourceLoader LOADER =
            new AxiomRegistry.SourceLoader() {
                @Override
                public AxiomData.AxiomTable readPackageResource(String packageName) {
                    return BuiltinAxioms.readPackageResourceFromClasspath(packageName);
                }

                @Override
                public Map<String, Type> readBuiltinsResource() {
                    return BuiltinAxioms.readBuiltinsResourceFromClasspath();
                }
            };

    @Override
    public AxiomRegistry.SourceLoader createLoader() {
        return LOADER;
    }
}
