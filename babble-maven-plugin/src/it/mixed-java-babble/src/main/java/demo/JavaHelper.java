package demo;

public final class JavaHelper {
    private JavaHelper() {}

    public static String decorate(String text) {
        return "[" + text + "]";
    }
}
