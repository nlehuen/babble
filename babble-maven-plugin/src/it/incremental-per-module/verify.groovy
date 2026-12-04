import java.nio.file.Files
import java.nio.file.Path

File settings = new File(basedir, "target/it-settings.xml")
String localRepoUrl = localRepositoryPath.toURI().toString()
def writeSettings = {
    settings.parentFile.mkdirs()
    settings.setText("""<settings>
  <profiles>
    <profile>
      <id>it-repo</id>
      <activation><activeByDefault>true</activeByDefault></activation>
      <repositories>
        <repository><id>local.central</id><url>${localRepoUrl}</url></repository>
        <repository><id>google-maven-central</id><url>https://maven-central.storage-download.googleapis.com/maven2</url></repository>
      </repositories>
      <pluginRepositories>
        <pluginRepository><id>local.central</id><url>${localRepoUrl}</url></pluginRepository>
        <pluginRepository><id>google-maven-central</id><url>https://maven-central.storage-download.googleapis.com/maven2</url></pluginRepository>
      </pluginRepositories>
    </profile>
  </profiles>
</settings>
""", "UTF-8")
}

def cleanTarget = {
    new File(basedir, "target/classes").deleteDir()
    new File(basedir, "target/babble-status").deleteDir()
}

def runMvn = { List<String> args ->
    writeSettings()
    List<String> cmd = ["mvn", "-B", "-o", "-s", settings.getAbsolutePath(),
                        "-Dmaven.repo.local=" + localRepositoryPath.getAbsolutePath()]
    cmd.addAll(args)
    Process proc = new ProcessBuilder(cmd)
            .directory(basedir)
            .redirectErrorStream(true)
            .start()
    String out = proc.inputStream.getText("UTF-8")
    int rc = proc.waitFor()
    assert rc == 0 : "mvn ${args} failed (exit ${rc}):\n${out}"
    return out
}

def snapshotOutputs = { Path classesDir ->
    Map<String, byte[]> map = new TreeMap<>()
    Files.walk(classesDir).filter { Files.isRegularFile(it) }.forEach { Path p ->
        String rel = classesDir.relativize(p).toString().replace('\\', '/')
        map.put(rel, Files.readAllBytes(p))
    }
    return map
}

Path classesDir = basedir.toPath().resolve("target/classes")
Path srcDir = basedir.toPath().resolve("src/main/babble")
Path siblingCls = classesDir.resolve("babble/sibling\$ba.class")
Path baseCls = classesDir.resolve("babble/base\$ba.class")

for (int opt : [0, 1, 2]) {
    // 1. Clean baseline build at -O<opt>
    cleanTarget()
    runMvn(["compile", "-Dbabble.opt=" + opt])
    long siblingMtime0 = Files.getLastModifiedTime(siblingCls).toMillis()
    long baseMtime0 = Files.getLastModifiedTime(baseCls).toMillis()
    Thread.sleep(1100)

    // 2. Edit leaf top.ba: ONLY top.ba should recompile; sibling.ba & base.ba stay untouched!
    Files.writeString(srcDir.resolve("top.ba"), """def mid = import("mid.ba")

export def compute = fn (x: int): int -> (
    mid.scale(x) + 10 + ${opt}
)
""")
    String leafOut = runMvn(["compile", "-Dbabble.opt=" + opt])
    assert leafOut.contains("Incrementally compiling 1 of 4 Babble source files") :
            "Expected 1-of-4 incremental compile at -O${opt}:\n${leafOut}"
    assert Files.getLastModifiedTime(siblingCls).toMillis() == siblingMtime0 :
            "Unrelated sibling.ba was recompiled on leaf edit at -O${opt}"
    assert Files.getLastModifiedTime(baseCls).toMillis() == baseMtime0 :
            "Unchanged upstream base.ba was recompiled on leaf edit at -O${opt}"

    Thread.sleep(1100)

    // 3. Edit upstream base.ba (inlined factor()!): base.ba, mid.ba, top.ba must all recompile,
    //    while unrelated sibling.ba stays completely untouched!
    Files.writeString(srcDir.resolve("base.ba"), """export def factor = fn (): int -> (
    ${5 + opt}
)
""")
    String upstreamOut = runMvn(["compile", "-Dbabble.opt=" + opt])
    assert upstreamOut.contains("Incrementally compiling 3 of 4 Babble source files") :
            "Expected 3-of-4 transitive incremental compile at -O${opt}:\n${upstreamOut}"
    assert Files.getLastModifiedTime(siblingCls).toMillis() == siblingMtime0 :
            "Unrelated sibling.ba was recompiled on upstream edit at -O${opt}"
    assert Files.getLastModifiedTime(baseCls).toMillis() > baseMtime0 :
            "Edited base.ba was not recompiled at -O${opt}"

    Map<String, byte[]> incrementalSnapshot = snapshotOutputs(classesDir)

    // 4. Clean build with exact same sources must produce 100% byte-identical .class files & index!
    cleanTarget()
    runMvn(["compile", "-Dbabble.opt=" + opt])
    Map<String, byte[]> cleanSnapshot = snapshotOutputs(classesDir)
    assert incrementalSnapshot.keySet() == cleanSnapshot.keySet() :
            "File sets differ at -O${opt}: inc=${incrementalSnapshot.keySet()} clean=${cleanSnapshot.keySet()}"
    for (String rel : cleanSnapshot.keySet()) {
        assert Arrays.equals(incrementalSnapshot.get(rel), cleanSnapshot.get(rel)) :
                "Byte mismatch after incremental compile at -O${opt} for ${rel}"
    }
}
