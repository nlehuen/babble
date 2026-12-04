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

class BasicLibraryTest {
    @Test
    void loadsCompiledMainAndTestBabbleModules() throws Exception {
        Launcher launcher =
                Launcher.open(
                        BasicLibraryTest.class.getClassLoader(), new StringWriter(), List.of());
        ScriptRuntime rt = new ScriptRuntime(null, null, null);
        Module app = launcher.loadModule("app.ba");
        Callable compute = (Callable) Members.select(app, "compute", "app");
        assertEquals(42, compute.call(rt, new Object[] {2}, null, null));

        Module helper = launcher.loadModule("app_test_helper.ba");
        Callable check = (Callable) Members.select(helper, "check", "helper");
        assertEquals(42, check.call(rt, new Object[0], null, null));
    }
}
