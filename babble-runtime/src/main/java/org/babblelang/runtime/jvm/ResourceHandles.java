package org.babblelang.runtime.jvm;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramSocket;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The JVM streams and sockets behind {@code std/io} and {@code std/net} file and socket objects
 * ({@code BIP051}), keyed by integer handles.
 *
 * <p>Each handle belongs to exactly one Babble resource object, which holds nothing but the handle:
 * the object stays {@code mut unique} although the stream it drives lives here. The checker cannot
 * see that invariant, so it is an axiom of this class ({@code BIP032} round 30): a Babble module
 * def holding these tables would make every resource object name mutable module state.
 */
public final class ResourceHandles {
    private static final AtomicInteger NEXT = new AtomicInteger();
    private static final ConcurrentHashMap<Integer, Closeable> RESOURCES =
            new ConcurrentHashMap<>();

    private ResourceHandles() {}

    /** Registers {@code resource} under a new handle. */
    public static int register(Closeable resource) {
        int id = NEXT.incrementAndGet();
        RESOURCES.put(id, resource);
        return id;
    }

    /** The input stream of {@code id}, or null once it is closed. */
    public static InputStream inputStream(int id) {
        return RESOURCES.get(id) instanceof InputStream in ? in : null;
    }

    /** The output stream of {@code id}, or null once it is closed. */
    public static OutputStream outputStream(int id) {
        return RESOURCES.get(id) instanceof OutputStream out ? out : null;
    }

    /** The socket of {@code id}, or null once it is closed. */
    public static Socket socket(int id) {
        return RESOURCES.get(id) instanceof Socket s ? s : null;
    }

    /** The server socket of {@code id}, or null once it is closed. */
    public static ServerSocket serverSocket(int id) {
        return RESOURCES.get(id) instanceof ServerSocket s ? s : null;
    }

    /** The datagram socket of {@code id}, or null once it is closed. */
    public static DatagramSocket datagramSocket(int id) {
        return RESOURCES.get(id) instanceof DatagramSocket s ? s : null;
    }

    /** Releases {@code id} and closes its resource; closing a released handle does nothing. */
    public static void close(int id) throws IOException {
        Closeable resource = RESOURCES.remove(id);
        if (resource != null) {
            resource.close();
        }
    }
}
