package gy.gov.moh.nphrl.labplatform.imports.internal;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * A raw HTTP/1.1 client on a plain {@link Socket} for the upload's socket cases (main-application plan 5c, steps S5.10b,
 * S5.10i and S5.10j; S5.10f later): it sends a request's head and as much of its body as a case needs, when the case
 * says, and reads the answer as the server wrote it (status, headers, body), with the time its status line arrived. Its
 * read timeout is the cases' hang guard.
 *
 * <p>Test support only; it prints nothing of what it sends or reads ({@link Answer#toString()} prints the status only).
 */
final class RawHttp implements AutoCloseable {

    /** The longest a case waits for an answer before it fails ("before a 30 s hang guard", E21). */
    static final Duration HANG_GUARD = Duration.ofSeconds(30);

    private final Socket socket;
    private final OutputStream out;
    private final InputStream in;
    private volatile long lastByteNanos;
    private final ByteArrayOutputStream sent = new ByteArrayOutputStream();
    private final AtomicBoolean trickling = new AtomicBoolean();

    RawHttp(int port) throws IOException {
        this.socket = new Socket("localhost", port);
        socket.setSoTimeout(Math.toIntExact(HANG_GUARD.toMillis()));
        socket.setTcpNoDelay(true);
        this.out = socket.getOutputStream();
        this.in = socket.getInputStream();
    }

    /** Sends {@code bytes} at once and records when the last of them left. */
    synchronized void send(byte[] bytes) throws IOException {
        out.write(bytes);
        out.flush();
        lastByteNanos = System.nanoTime();
        sent.writeBytes(bytes);
    }

    /** Every byte written so far, head and body: what a case's control reads, never printed. */
    synchronized byte[] sent() {
        return sent.toByteArray();
    }

    /**
     * Sends {@code bytes} one byte every {@code gap} on a thread of its own, the first at once, until all are sent, the
     * connection fails, or the trickle is stopped. Returns at once.
     */
    void trickle(byte[] bytes, Duration gap) {
        trickling.set(true);
        Thread sender = Thread.ofPlatform().daemon().name("raw-http-trickle").unstarted(() -> {
            try {
                for (byte one : bytes) {
                    if (!trickling.get()) {
                        return;
                    }
                    send(new byte[] {one});
                    Thread.sleep(gap.toMillis());
                }
            } catch (IOException | InterruptedException ended) {
                // The server closed the connection or the case stopped: the trickle ends.
            }
        });
        sender.setUncaughtExceptionHandler((thread, failure) -> {});
        sender.start();
    }

    /** Stops a trickle at its next byte. */
    void stopTrickling() {
        trickling.set(false);
    }

    /** Closes the sending side only: the server reads the end of the stream mid-body. */
    void shutdownOutput() throws IOException {
        socket.shutdownOutput();
    }

    /** Ends the connection with a reset (RST), as a client that is killed does. */
    void reset() throws IOException {
        stopTrickling();
        socket.setSoLinger(true, 0);
        socket.close();
    }

    /** When the last byte left, as {@link System#nanoTime()}. */
    long lastByteNanos() {
        return lastByteNanos;
    }

    /**
     * Reads one answer: the status line, the headers, and the body by its length, its chunks, or up to the end of the
     * connection.
     *
     * @throws java.net.SocketTimeoutException when nothing arrives within the hang guard
     */
    Answer readAnswer() throws IOException {
        String statusLine = line();
        long arrived = System.nanoTime();
        int status = Integer.parseInt(statusLine.split(" ")[1]);
        Map<String, String> headers = new HashMap<>();
        for (String header = line(); !header.isEmpty(); header = line()) {
            int colon = header.indexOf(':');
            headers.put(
                    header.substring(0, colon).trim().toLowerCase(Locale.ROOT),
                    header.substring(colon + 1).trim());
        }
        byte[] body;
        if (status == 100) {
            body = new byte[0];
        } else if (headers.containsKey("content-length")) {
            body = in.readNBytes(Integer.parseInt(headers.get("content-length")));
        } else if ("chunked".equalsIgnoreCase(headers.get("transfer-encoding"))) {
            body = chunked();
        } else {
            body = in.readAllBytes();
        }
        return new Answer(status, headers, new String(body, StandardCharsets.UTF_8), arrived);
    }

    private byte[] chunked() throws IOException {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        while (true) {
            int size = Integer.parseInt(line().split(";")[0].trim(), 16);
            if (size == 0) {
                String trailer = line();
                while (!trailer.isEmpty()) {
                    trailer = line();
                }
                return body.toByteArray();
            }
            body.write(in.readNBytes(size));
            line();
        }
    }

    private String line() throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        int previous = -1;
        while (true) {
            int next = in.read();
            if (next < 0) {
                throw new IOException("the connection ended in the middle of a line");
            }
            if (previous == '\r' && next == '\n') {
                byte[] bytes = line.toByteArray();
                return new String(bytes, 0, bytes.length - 1, StandardCharsets.US_ASCII);
            }
            line.write(next);
            previous = next;
        }
    }

    @Override
    public void close() throws IOException {
        stopTrickling();
        socket.close();
    }

    /** One answer as read: its status, headers (names in lower case), body, and when its status line arrived. */
    record Answer(int status, Map<String, String> headers, String body, long arrivedNanos) {

        /** Prints the status only. */
        @Override
        public String toString() {
            return "Answer[" + status + "]";
        }
    }
}
