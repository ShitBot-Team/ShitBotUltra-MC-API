package shitbotteam.ultra.minecraft.bridge;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import shitbotteam.ultra.minecraft.api.Protocol;

/**
 * Pure Java 8 RFC 6455 WebSocket transport (zero OkHttp / Okio / Kotlin dependencies).
 * Enforces no redirects, no extensions, strict UTF-8, bounded headers/frames, masked client
 * frames, mandatory HTTPS hostname verification for {@code wss://}, and no secret logging.
 */
final class SocketTransport implements AutoCloseable {
    private static final String WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
    private static final int CONNECT_TIMEOUT_MS = 10_000;
    private static final int HANDSHAKE_TIMEOUT_MS = 10_000;
    private static final int MAX_HEADER_BYTES = 16 * 1024;
    private static final int MAX_HEADERS = 128;
    private static final long PING_INTERVAL_SECONDS = 20L;
    private static final byte[] EMPTY = new byte[0];
    private static final OutFrame POISON = new OutFrame(-1, EMPTY, false);
    private static final SecureRandom RANDOM = new SecureRandom();

    interface BridgeSocket {
        boolean send(String text);
        long queueSize();
        void cancel();
    }

    interface Listener {
        void opened(BridgeSocket socket);
        void text(String message);
        void lost(String code, String message, boolean permanent);
    }

    private final AtomicInteger connSeq = new AtomicInteger();
    private final ScheduledExecutorService pingScheduler = createPingScheduler();
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile Connection active;

    private static ScheduledExecutorService createPingScheduler() {
        ScheduledThreadPoolExecutor exec = new ScheduledThreadPoolExecutor(1, r -> {
            Thread t = new Thread(r, "sbu-ws-ping");
            t.setDaemon(true);
            return t;
        });
        exec.setRemoveOnCancelPolicy(true);
        return exec;
    }

    BridgeSocket connect(ClientOptions options, Listener listener) {
        String token = options.token.get();
        if (token == null) throw new IllegalArgumentException("Node credential unavailable");
        token = token.trim();
        if (token.length() < 32 || token.length() > 4096) {
            throw new IllegalArgumentException("Node credential has invalid length");
        }
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            if (c < 0x21 || c > 0x7e) {
                throw new IllegalArgumentException("Node credential must be printable ASCII without whitespace");
            }
        }
        URI uri = options.endpoint;
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        boolean secure;
        if ("wss".equals(scheme)) {
            secure = true;
        } else if ("ws".equals(scheme)) {
            secure = false;
        } else {
            throw new IllegalArgumentException("Endpoint scheme must be ws or wss");
        }
        String host = uri.getHost();
        if (host == null || host.isEmpty()) {
            throw new IllegalArgumentException("Endpoint host is missing");
        }
        int port = uri.getPort() > 0 ? uri.getPort() : (secure ? 443 : 80);
        String rawPath = uri.getRawPath();
        String rawQuery = uri.getRawQuery();
        String target = (rawPath == null || rawPath.isEmpty()) ? "/" : rawPath;
        if (rawQuery != null && !rawQuery.isEmpty()) {
            target = target + "?" + rawQuery;
        }
        String hostHeader = host.indexOf(':') >= 0 ? "[" + host + "]" : host;
        if ((secure && port != 443) || (!secure && port != 80)) {
            hostHeader = hostHeader + ":" + port;
        }
        assertHeaderSafe(target, "target");
        assertHeaderSafe(hostHeader, "Host");
        assertHeaderSafe(options.nodeId, "X-SBU-Node-ID");
        assertHeaderSafe(Protocol.CLIENT_HEADER_VALUE, "X-SBU-Client");
        assertHeaderSafe(Protocol.API_VERSION, "X-SBU-MC-API-Version");

        if (closed.get()) {
            throw new IllegalStateException("Transport is closed");
        }
        int id = connSeq.incrementAndGet();
        Connection conn = new Connection(id, secure, host, port, hostHeader, target, token, options.nodeId, listener);
        active = conn;
        conn.start();
        return conn;
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        Connection conn = active;
        active = null;
        if (conn != null) conn.cancel();
        pingScheduler.shutdownNow();
    }

    private final class Connection implements BridgeSocket {
        private final int id;
        private final boolean secure;
        private final String host;
        private final int port;
        private final String hostHeader;
        private final String target;
        private final String token;
        private final String nodeId;
        private final Listener listener;

        private final AtomicBoolean terminal = new AtomicBoolean();
        private final AtomicLong pendingBytes = new AtomicLong();
        private final LinkedBlockingQueue<OutFrame> outbound = new LinkedBlockingQueue<OutFrame>();
        private volatile Socket socket;
        private volatile BufferedOutputStream out;
        private volatile ScheduledFuture<?> pingTask;
        private volatile Thread writerThread;

        Connection(int id, boolean secure, String host, int port, String hostHeader,
                   String target, String token, String nodeId, Listener listener) {
            this.id = id;
            this.secure = secure;
            this.host = host;
            this.port = port;
            this.hostHeader = hostHeader;
            this.target = target;
            this.token = token;
            this.nodeId = nodeId;
            this.listener = listener;
        }

        void start() {
            Thread reader = new Thread(this::runIo, "sbu-ws-in-" + id);
            reader.setDaemon(true);
            reader.start();
        }

        @Override
        public boolean send(String text) {
            if (text == null || terminal.get()) return false;
            byte[] payload = text.getBytes(StandardCharsets.UTF_8);
            if (payload.length > Protocol.MAX_MESSAGE_BYTES) return false;
            return enqueue(new OutFrame(0x1, payload, true));
        }

        @Override
        public long queueSize() {
            return Math.max(0L, pendingBytes.get());
        }

        @Override
        public void cancel() {
            terminal.set(true);
            shutdownResources();
        }

        private boolean enqueue(OutFrame frame) {
            if (terminal.get()) return false;
            if (frame.counted) {
                pendingBytes.addAndGet(frame.payload.length);
            }
            if (!outbound.offer(frame)) {
                if (frame.counted) pendingBytes.addAndGet(-frame.payload.length);
                return false;
            }
            return true;
        }

        private void fail(String code, String message, boolean permanent) {
            boolean notify = terminal.compareAndSet(false, true);
            shutdownResources();
            if (notify) {
                listener.lost(code, message, permanent);
            }
        }

        private void shutdownResources() {
            ScheduledFuture<?> p = pingTask;
            pingTask = null;
            if (p != null) p.cancel(false);
            outbound.clear();
            pendingBytes.set(0L);
            outbound.offer(POISON);
            Socket s = socket;
            socket = null;
            if (s != null) {
                try { s.close(); } catch (IOException ignored) { }
            }
            Thread w = writerThread;
            if (w != null && w != Thread.currentThread()) {
                w.interrupt();
            }
        }

        private void runIo() {
            try {
                Socket connected = openSocket();
                if (terminal.get()) {
                    closeQuietly(connected);
                    return;
                }
                DataInputStream in = new DataInputStream(new BufferedInputStream(connected.getInputStream(), 8192));
                BufferedOutputStream bos = new BufferedOutputStream(connected.getOutputStream(), 8192);
                this.out = bos;

                if (!performHandshake(in, bos)) {
                    return;
                }
                connected.setSoTimeout(0);
                if (terminal.get()) {
                    closeQuietly(connected);
                    return;
                }

                Thread writer = new Thread(this::runWriter, "sbu-ws-out-" + id);
                writer.setDaemon(true);
                this.writerThread = writer;
                writer.start();

                if (!closed.get() && !terminal.get()) {
                    pingTask = pingScheduler.scheduleWithFixedDelay(
                            () -> enqueue(new OutFrame(0x9, EMPTY, false)),
                            PING_INTERVAL_SECONDS, PING_INTERVAL_SECONDS, TimeUnit.SECONDS);
                }

                listener.opened(this);
                readFrames(in);
            } catch (IOException io) {
                if (!terminal.get()) {
                    fail("NODE_OFFLINE", "Unable to reach Core", false);
                }
            } catch (Throwable err) {
                if (!terminal.get()) {
                    fail("NODE_OFFLINE", "Unable to reach Core", false);
                }
            }
        }

        private Socket openSocket() throws IOException {
            Socket raw = new Socket();
            this.socket = raw;
            if (terminal.get()) {
                closeQuietly(raw);
                throw new IOException("Canceled");
            }
            raw.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT_MS);
            raw.setTcpNoDelay(true);
            raw.setSoTimeout(HANDSHAKE_TIMEOUT_MS);
            if (!secure) {
                return raw;
            }
            SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
            SSLSocket ssl = (SSLSocket) factory.createSocket(raw, host, port, true);
            SSLParameters params = ssl.getSSLParameters();
            params.setEndpointIdentificationAlgorithm("HTTPS");
            if (isDnsHostname(host)) {
                params.setServerNames(Collections.singletonList(new SNIHostName(host)));
            }
            ssl.setSSLParameters(params);
            this.socket = ssl;
            if (terminal.get()) {
                closeQuietly(ssl);
                throw new IOException("Canceled");
            }
            ssl.startHandshake();
            return ssl;
        }

        private boolean performHandshake(DataInputStream in, BufferedOutputStream bos) throws IOException {
            byte[] nonce = new byte[16];
            RANDOM.nextBytes(nonce);
            String key = Base64.getEncoder().encodeToString(nonce);

            StringBuilder req = new StringBuilder(384);
            req.append("GET ").append(target).append(" HTTP/1.1\r\n")
                    .append("Host: ").append(hostHeader).append("\r\n")
                    .append("Upgrade: websocket\r\n")
                    .append("Connection: Upgrade\r\n")
                    .append("Sec-WebSocket-Key: ").append(key).append("\r\n")
                    .append("Sec-WebSocket-Version: 13\r\n")
                    .append("Authorization: Bearer ").append(token).append("\r\n")
                    .append("X-SBU-Node-ID: ").append(nodeId).append("\r\n")
                    .append("X-SBU-Client: ").append(Protocol.CLIENT_HEADER_VALUE).append("\r\n")
                    .append("X-SBU-MC-API-Version: ").append(Protocol.API_VERSION).append("\r\n\r\n");
            bos.write(req.toString().getBytes(StandardCharsets.US_ASCII));
            bos.flush();

            String headerBlock = readHeaderBlock(in);
            String[] lines = headerBlock.split("\r\n");
            if (lines.length == 0) {
                fail("NODE_OFFLINE", "Unable to reach Core", false);
                return false;
            }
            int status = parseHttpStatus(lines[0]);
            if (status == 426) {
                fail("INCOMPATIBLE_VERSION",
                        "Core rejected this client version (HTTP 426). Please update ShitBotUltra-MC-API and your Minecraft plugin.",
                        true);
                return false;
            }
            if (status != 101) {
                boolean permanent = status == 400 || status == 401 || status == 403 || status == 404
                        || (status >= 300 && status < 400);
                String msg = permanent
                        ? "Core rejected connection (HTTP " + status + "). Check endpoint, node ID, sbu header and node token."
                        : (status > 0 ? "Core temporarily unavailable (HTTP " + status + ")" : "Unable to reach Core");
                fail(permanent ? "AUTH_OR_ENDPOINT_REJECTED" : "NODE_OFFLINE", msg, permanent);
                return false;
            }

            Map<String, String> headers = new LinkedHashMap<String, String>();
            for (int i = 1; i < lines.length; i++) {
                String line = lines[i];
                if (line.isEmpty()) continue;
                int colon = line.indexOf(':');
                if (colon <= 0) {
                    fail("PROTOCOL_MISMATCH", "Malformed WebSocket handshake header", true);
                    return false;
                }
                if (headers.size() >= MAX_HEADERS) {
                    fail("PROTOCOL_MISMATCH", "Too many WebSocket handshake headers", true);
                    return false;
                }
                String name = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                String val = line.substring(colon + 1).trim();
                headers.merge(name, val, (a, b) -> a + ", " + b);
            }

            if (headers.containsKey("sec-websocket-extensions")) {
                fail("PROTOCOL_MISMATCH", "Unexpected WebSocket extension negotiated", true);
                return false;
            }
            String upgrade = headers.get("upgrade");
            String connection = headers.get("connection");
            String accept = headers.get("sec-websocket-accept");
            if (upgrade == null || !"websocket".equalsIgnoreCase(upgrade)
                    || connection == null || !containsToken(connection, "upgrade")
                    || accept == null) {
                fail("PROTOCOL_MISMATCH", "Invalid WebSocket upgrade response", true);
                return false;
            }
            String expected = expectedAccept(key);
            if (!MessageDigest.isEqual(
                    expected.getBytes(StandardCharsets.US_ASCII),
                    accept.getBytes(StandardCharsets.US_ASCII))) {
                fail("PROTOCOL_MISMATCH", "Invalid Sec-WebSocket-Accept header", true);
                return false;
            }
            return true;
        }

        private void runWriter() {
            BufferedOutputStream bos = this.out;
            if (bos == null) return;
            byte[] mask = new byte[4];
            try {
                while (!terminal.get()) {
                    OutFrame frame = outbound.take();
                    if (frame == POISON) break;
                    if (frame.counted) {
                        pendingBytes.addAndGet(-frame.payload.length);
                    }
                    writeMaskedFrame(bos, frame.opcode, frame.payload, mask);
                    if (frame.opcode == 0x8) break;
                }
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            } catch (IOException io) {
                if (!terminal.get()) {
                    fail("NODE_OFFLINE", "Unable to reach Core", false);
                }
            }
        }

        private void readFrames(DataInputStream in) throws IOException {
            boolean inFragment = false;
            ByteArrayOutputStream fragmentBuf = null;
            int maxBytes = Protocol.MAX_MESSAGE_BYTES;

            while (!terminal.get()) {
                int b0;
                try {
                    b0 = in.readUnsignedByte();
                } catch (EOFException eof) {
                    if (!terminal.get()) {
                        fail("NODE_OFFLINE", "Connection closed by Core", false);
                    }
                    return;
                }
                int b1 = in.readUnsignedByte();
                boolean fin = (b0 & 0x80) != 0;
                int rsv = b0 & 0x70;
                int opcode = b0 & 0x0F;
                boolean masked = (b1 & 0x80) != 0;
                long len = b1 & 0x7F;

                if (rsv != 0 || masked) {
                    fail("PROTOCOL_MISMATCH", "Invalid WebSocket frame header", true);
                    return;
                }
                if (len == 126) {
                    len = in.readUnsignedShort();
                } else if (len == 127) {
                    len = in.readLong();
                    if (len < 0L) {
                        fail("PROTOCOL_MISMATCH", "Invalid WebSocket frame length", true);
                        return;
                    }
                }

                if (opcode >= 0x8) {
                    if (!fin || len > 125L) {
                        fail("PROTOCOL_MISMATCH", "Invalid WebSocket control frame", true);
                        return;
                    }
                    byte[] payload = len == 0L ? EMPTY : new byte[(int) len];
                    if (payload.length > 0) in.readFully(payload);
                    if (opcode == 0x8) {
                        int code = 0;
                        if (payload.length == 1) {
                            fail("PROTOCOL_MISMATCH", "Malformed WebSocket close frame", true);
                            return;
                        }
                        if (payload.length >= 2) {
                            code = ((payload[0] & 0xFF) << 8) | (payload[1] & 0xFF);
                        }
                        enqueue(new OutFrame(0x8, EMPTY, false));
                        String safeReason = code == 1008
                                ? "Core closed connection due to policy or version incompatibility"
                                : "Connection closed by Core";
                        fail("NODE_OFFLINE", safeReason, code == 1008);
                        return;
                    }
                    if (opcode == 0x9) {
                        enqueue(new OutFrame(0xA, payload, false));
                        continue;
                    }
                    if (opcode == 0xA) {
                        continue;
                    }
                    fail("PROTOCOL_MISMATCH", "Unsupported WebSocket control opcode", true);
                    return;
                }

                if (opcode == 0x2) {
                    fail("PROTOCOL_MISMATCH", "Binary WebSocket frames are not supported", true);
                    return;
                }
                if (opcode == 0x1) {
                    if (inFragment) {
                        fail("PROTOCOL_MISMATCH", "Unexpected text frame during fragmented message", true);
                        return;
                    }
                    if (len > maxBytes) {
                        fail("MESSAGE_TOO_LARGE", "Inbound Bridge message exceeds size limit", true);
                        return;
                    }
                    byte[] payload = len == 0L ? EMPTY : new byte[(int) len];
                    if (payload.length > 0) in.readFully(payload);
                    if (fin) {
                        deliverText(payload);
                    } else {
                        inFragment = true;
                        fragmentBuf = new ByteArrayOutputStream(Math.min(Math.max(payload.length, 256), maxBytes));
                        fragmentBuf.write(payload);
                    }
                    continue;
                }
                if (opcode == 0x0) {
                    if (!inFragment || fragmentBuf == null) {
                        fail("PROTOCOL_MISMATCH", "Unexpected WebSocket continuation frame", true);
                        return;
                    }
                    if (len > maxBytes || fragmentBuf.size() + len > maxBytes) {
                        fail("MESSAGE_TOO_LARGE", "Inbound Bridge message exceeds size limit", true);
                        return;
                    }
                    byte[] payload = len == 0L ? EMPTY : new byte[(int) len];
                    if (payload.length > 0) in.readFully(payload);
                    fragmentBuf.write(payload);
                    if (fin) {
                        byte[] complete = fragmentBuf.toByteArray();
                        fragmentBuf = null;
                        inFragment = false;
                        deliverText(complete);
                    }
                    continue;
                }
                fail("PROTOCOL_MISMATCH", "Unsupported WebSocket data opcode", true);
                return;
            }
        }

        private void deliverText(byte[] utf8) {
            String text;
            try {
                CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT);
                text = decoder.decode(ByteBuffer.wrap(utf8)).toString();
            } catch (CharacterCodingException badUtf8) {
                fail("PROTOCOL_MISMATCH", "Invalid UTF-8 in WebSocket text frame", true);
                return;
            }
            if (text.length() > Protocol.MAX_MESSAGE_BYTES) {
                fail("MESSAGE_TOO_LARGE", "Inbound Bridge message exceeds size limit", true);
                return;
            }
            if (!terminal.get()) {
                listener.text(text);
            }
        }
    }

    private static void writeMaskedFrame(BufferedOutputStream bos, int opcode, byte[] payload, byte[] mask)
            throws IOException {
        bos.write(0x80 | (opcode & 0x0F));
        int len = payload.length;
        if (len < 126) {
            bos.write(0x80 | len);
        } else if (len <= 0xFFFF) {
            bos.write(0x80 | 126);
            bos.write((len >>> 8) & 0xFF);
            bos.write(len & 0xFF);
        } else {
            bos.write(0x80 | 127);
            long l = len;
            for (int shift = 56; shift >= 0; shift -= 8) {
                bos.write((int) ((l >>> shift) & 0xFF));
            }
        }
        RANDOM.nextBytes(mask);
        bos.write(mask);
        if (len > 0) {
            byte[] masked = new byte[len];
            for (int i = 0; i < len; i++) {
                masked[i] = (byte) (payload[i] ^ mask[i & 3]);
            }
            bos.write(masked);
        }
        bos.flush();
    }

    private static String readHeaderBlock(DataInputStream in) throws IOException {
        ByteArrayOutputStream raw = new ByteArrayOutputStream(256);
        int match = 0;
        while (match < 4) {
            int b = in.read();
            if (b < 0) throw new EOFException("EOF during WebSocket handshake");
            if (raw.size() >= MAX_HEADER_BYTES) {
                throw new IOException("Handshake header block too large");
            }
            raw.write(b);
            if ((match == 0 && b == '\r') || (match == 1 && b == '\n')
                    || (match == 2 && b == '\r') || (match == 3 && b == '\n')) {
                match++;
            } else {
                match = (b == '\r') ? 1 : 0;
            }
        }
        return new String(raw.toByteArray(), StandardCharsets.US_ASCII);
    }

    private static int parseHttpStatus(String statusLine) {
        if (!statusLine.startsWith("HTTP/1.1 ") && !statusLine.startsWith("HTTP/1.0 ")) {
            return 0;
        }
        if (statusLine.length() < 12) return 0;
        try {
            return Integer.parseInt(statusLine.substring(9, 12));
        } catch (NumberFormatException bad) {
            return 0;
        }
    }

    private static boolean containsToken(String headerValue, String token) {
        String[] parts = headerValue.split(",");
        for (String part : parts) {
            if (token.equalsIgnoreCase(part.trim())) return true;
        }
        return false;
    }

    private static String expectedAccept(String key) {
        try {
            MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
            byte[] digest = sha1.digest((key + WS_GUID).getBytes(StandardCharsets.US_ASCII));
            return Base64.getEncoder().encodeToString(digest);
        } catch (Exception fatal) {
            throw new IllegalStateException("SHA-1 unavailable", fatal);
        }
    }

    private static boolean isDnsHostname(String host) {
        if (host.isEmpty() || host.indexOf(':') >= 0) return false;
        boolean allDigitsOrDots = true;
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            if (!(c == '.' || (c >= '0' && c <= '9'))) {
                allDigitsOrDots = false;
                break;
            }
        }
        return !allDigitsOrDots;
    }

    private static void assertHeaderSafe(String value, String field) {
        if (value == null) throw new IllegalArgumentException("Missing header value: " + field);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c == 0x7f) {
                throw new IllegalArgumentException("Invalid control character in " + field);
            }
        }
    }

    private static void closeQuietly(Socket socket) {
        if (socket != null) {
            try { socket.close(); } catch (IOException ignored) { }
        }
    }

    private static final class OutFrame {
        final int opcode;
        final byte[] payload;
        final boolean counted;

        OutFrame(int opcode, byte[] payload, boolean counted) {
            this.opcode = opcode;
            this.payload = payload;
            this.counted = counted;
        }
    }
}
