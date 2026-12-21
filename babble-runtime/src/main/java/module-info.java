module org.babblelang.runtime {
    exports org.babblelang.common;
    exports org.babblelang.effects;
    exports org.babblelang.runtime.jvm;
    exports org.babblelang.runtime.jvm.mmap;
    exports org.babblelang.runtime.jvm.natives;
    exports org.babblelang.runtime.jvm.natives.java;
    exports org.babblelang.runtime.tensor;

    uses org.babblelang.runtime.jvm.ModuleCompiler;
    uses org.babblelang.runtime.jvm.PlatformRuntime;
    uses org.babblelang.runtime.tensor.TensorBackend;
}
