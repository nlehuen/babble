File jar = new File(basedir, "target/standalone-jar-1.0-SNAPSHOT-standalone.jar")
assert jar.isFile() : "Missing standalone JAR: " + jar

String javaBin = new File(System.getProperty("java.home"), "bin/java").getAbsolutePath()
Process proc = new ProcessBuilder(javaBin, "-jar", jar.getAbsolutePath(), "world")
        .redirectErrorStream(true)
        .start()
String out = proc.inputStream.getText("UTF-8")
int rc = proc.waitFor()
assert rc == 0 : "java -jar failed (exit " + rc + "): " + out
assert out.trim() == "Hello standalone world" : "Unexpected output: " + out
