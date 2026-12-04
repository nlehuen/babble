File log = new File(basedir, "build.log")
String logText = log.getText("UTF-8")
assert logText.contains("Compiling 2 Babble source files") : "First compile did not run:\n" + logText
assert logText.contains("Nothing to compile - all Babble classes are up to date") :
        "Second compile did not skip:\n" + logText

File keepCls = new File(basedir, "target/classes/babble/keep\$ba.class")
File oldCls = new File(basedir, "target/classes/babble/old\$ba.class")
assert keepCls.isFile() : "Missing keep class: " + keepCls
assert oldCls.isFile() : "Missing old class: " + oldCls

File oldSrc = new File(basedir, "src/main/babble/old.ba")
assert oldSrc.delete() : "Failed to delete " + oldSrc

// Re-invoke Maven compile offline with matching repository IDs; stale old$ba.class must be pruned.
File settings = new File(basedir, "target/it-settings.xml")
String localRepoUrl = localRepositoryPath.toURI().toString()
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

Process proc = new ProcessBuilder(
        "mvn", "-B", "-o",
        "-s", settings.getAbsolutePath(),
        "-Dmaven.repo.local=" + localRepositoryPath.getAbsolutePath(),
        "compile")
        .directory(basedir)
        .redirectErrorStream(true)
        .start()
String rebuildOut = proc.inputStream.getText("UTF-8")
int rc = proc.waitFor()
assert rc == 0 : "Third compile failed (exit " + rc + "):\n" + rebuildOut
assert keepCls.isFile() : "keep class disappeared after prune"
assert !oldCls.exists() : "Stale class was not pruned: " + oldCls
