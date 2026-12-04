package demo;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.StringWriter;
import java.util.List;
import org.babblelang.runtime.jvm.Callable;
import org.babblelang.runtime.jvm.Launcher;
import org.babblelang.runtime.jvm.Members;
import org.babblelang.runtime.jvm.Module;
import org.babblelang.runtime.jvm.ScriptRuntime;
import org.junit.jupiter.api.Test;

class MixedJavaBabbleTest {
    @Test
    void babbleImplementsJavaInterfaceAndCallsJavaHelper() throws Exception {
        Launcher launcher =
                Launcher.open(
                        MixedJavaBabbleTest.class.getClassLoader(), new StringWriter(), List.of());
        ScriptRuntime rt = new ScriptRuntime(null, null, null);
        Module mod = launcher.loadModule("greeter.ba");
        Callable makeGreeter = (Callable) Members.select(mod, "makeGreeter", "greeter");
        Greeter greeter = (Greeter) makeGreeter.call(rt, new Object[] {"Hello"}, null, null);
        assertEquals("[Hello, Maven]", greeter.greet("Maven"));
    }
}
