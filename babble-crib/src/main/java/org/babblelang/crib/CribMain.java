package org.babblelang.crib;

import java.io.PrintWriter;

/**
 * Standalone entry point for {@code java -jar babble-crib-<version>.jar [options]} ({@code
 * BIP055-D7}).
 */
public final class CribMain {
    private CribMain() {}

    public static void main(String[] args) {
        int status =
                CribCli.run(
                        args, new PrintWriter(System.out, true), new PrintWriter(System.err, true));
        if (status != 0) {
            System.exit(status);
        }
    }
}
