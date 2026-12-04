File log = new File(basedir, "build.log")
String logText = log.getText("UTF-8")
assert logText.contains("Unformatted Babble file: src/main/babble/messy.ba") :
        "Expected unformatted diagnostic in build.log:\n" + logText
assert logText.contains("run 'mvn babble:format' to fix") :
        "Expected fix hint in build.log:\n" + logText
