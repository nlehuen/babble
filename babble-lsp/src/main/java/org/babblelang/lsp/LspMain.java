package org.babblelang.lsp;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Command-line entrypoint for {@code babble-lsp} and {@code babble -lsp} / {@code babble -mcp}
 * ({@code BIP086-D4}, {@code BIP086-D9}).
 */
public final class LspMain {
    static final String USAGE =
            """
            Usage: java -jar babble-lsp.jar [options]
              --stdio              Run LSP 3.17 over standard input/output (default)
              --tcp <port>         Listen for LSP 3.17 connections on 127.0.0.1:<port>
              --mcp                Run read-only Model Context Protocol (MCP) server over stdio
              --root <dir>         Workspace root directory (default: current directory)
              -I <dir>             Add a module search path root (repeatable)
              --classpath <cp>     Add Java interop classpath entries (path-separator delimited)
              --no-std-override    Lock std/... imports to the embedded standard library
              --no-oracle          Disable JVM babble-core oracle (pure-Babble Tier-2 mode only)
              --debounce-ms <ms>   Set oracle diagnostic debounce delay in milliseconds (default: 80)
              --no-debounce        Disable 80 ms diagnostic debounce (synchronous test mode)
              -help, --help        Print this usage message
            """;

    private LspMain() {}

    public static void main(String[] args) throws IOException {
        int code = run(args, System.in, System.out, System.err, false);
        if (code != 0) {
            System.exit(code);
        }
    }

    /** Runs LSP or MCP server, returning process exit status (0 on clean shutdown). */
    public static int run(
            String[] args,
            InputStream in,
            OutputStream protocolOut,
            PrintStream logErr,
            boolean defaultMcp)
            throws IOException {
        boolean mcp = defaultMcp;
        int tcpPort = -1;
        Path root = Path.of(".").toAbsolutePath().normalize();
        List<Path> extraSearch = new ArrayList<>();
        List<Path> extraCp = new ArrayList<>();
        boolean allowStdOverride = true;
        boolean oracleEnabled = true;
        long debounceMs = JsonRpcTransport.DEFAULT_DEBOUNCE_MS;

        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            switch (arg) {
                case "--stdio" -> {
                    mcp = false;
                    tcpPort = -1;
                }
                case "--mcp" -> mcp = true;
                case "--tcp" -> {
                    if (i + 1 >= args.length) {
                        logErr.println("Missing port after --tcp");
                        return 2;
                    }
                    tcpPort = Integer.parseInt(args[++i]);
                }
                case "--root" -> {
                    if (i + 1 >= args.length) {
                        logErr.println("Missing directory after --root");
                        return 2;
                    }
                    root = Path.of(args[++i]).toAbsolutePath().normalize();
                }
                case "-I" -> {
                    if (i + 1 >= args.length) {
                        logErr.println("Missing directory after -I");
                        return 2;
                    }
                    extraSearch.add(Path.of(args[++i]).toAbsolutePath().normalize());
                }
                case "--classpath" -> {
                    if (i + 1 >= args.length) {
                        logErr.println("Missing value after --classpath");
                        return 2;
                    }
                    for (String part :
                            args[++i].split(
                                    java.util.regex.Pattern.quote(java.io.File.pathSeparator))) {
                        if (!part.isBlank()) {
                            extraCp.add(Path.of(part.trim()).toAbsolutePath().normalize());
                        }
                    }
                }
                case "--no-std-override" -> allowStdOverride = false;
                case "--no-oracle" -> oracleEnabled = false;
                case "--debounce-ms" -> {
                    if (i + 1 >= args.length) {
                        logErr.println("Missing milliseconds after --debounce-ms");
                        return 2;
                    }
                    debounceMs = Math.max(0L, Long.parseLong(args[++i]));
                }
                case "--no-debounce" -> debounceMs = 0L;
                case "-help", "--help", "-h" -> {
                    logErr.print(USAGE);
                    return 0;
                }
                default -> {
                    logErr.println("Unknown option: " + arg);
                    logErr.print(USAGE);
                    return 2;
                }
            }
        }

        // Redirect System.out to stderr while serving stdio so stray logs never corrupt JSON-RPC
        PrintStream savedOut = System.out;
        if (tcpPort < 0 && protocolOut == savedOut) {
            System.setOut(logErr);
        }
        try {
            WorkspaceDiscovery.WorkspaceLayout layout =
                    WorkspaceDiscovery.discover(root, extraSearch, extraCp);
            if (tcpPort >= 0) {
                try (ServerSocket serverSocket =
                        new ServerSocket(tcpPort, 4, InetAddress.getLoopbackAddress())) {
                    logErr.println(
                            "[babble-lsp] Listening on 127.0.0.1:" + serverSocket.getLocalPort());
                    while (!Thread.currentThread().isInterrupted() && !serverSocket.isClosed()) {
                        try (Socket client = serverSocket.accept();
                                BabbleLspHost sessionHost =
                                        new BabbleLspHost(
                                                layout, oracleEnabled, allowStdOverride)) {
                            JsonRpcTransport sessionTransport =
                                    new JsonRpcTransport(sessionHost, layout.root(), debounceMs);
                            sessionTransport.serveLsp(
                                    client.getInputStream(), client.getOutputStream());
                        } catch (IOException e) {
                            if (serverSocket.isClosed()) {
                                break;
                            }
                            logErr.println("[babble-lsp] TCP session closed: " + e.getMessage());
                        }
                    }
                }
                return 0;
            }
            try (BabbleLspHost host = new BabbleLspHost(layout, oracleEnabled, allowStdOverride)) {
                JsonRpcTransport transport = new JsonRpcTransport(host, layout.root(), debounceMs);
                if (mcp) {
                    transport.serveMcp(in, protocolOut);
                } else {
                    transport.serveLsp(in, protocolOut);
                }
            }
            return 0;
        } finally {
            System.setOut(savedOut);
        }
    }
}
