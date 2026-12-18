package shitbotteam.ultra.minecraft.bridge;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import java.util.function.Function;
import shitbotteam.ultra.minecraft.api.Protocol;

/** Minimal RFC 6455 loopback server in pure Java 8 for verifying SocketTransport + ManagedBridgeClient. */
final class TestBridgeServer implements AutoCloseable {
    static final class HandshakeRequest {
        final String path;
        final Map<String, String> headers;

        HandshakeRequest(String path, Map<String, String> headers) {
            this.path = path;
            this.headers = headers;
        }
    }

    static final class Session {
        private final Socket socket;
        private final OutputStream out;
        private final AtomicLong seq = new AtomicLong();
        private final Object writeLock = new Object();
        volatile String nodeId = "";
        volatile String bootId = "";

        Session(Socket socket, OutputStream out) {
            this.socket = socket;
            this.out = out;
        }

        void sendWelcome(String sessionId, long resumeSeq, boolean snapshotRequired) throws IOException {
            sendWelcomeWithSbu(Protocol.SBU_TAG, sessionId, resumeSeq, snapshotRequired);
        }

        void sendWelcomeWithSbu(String sbu, String sessionId, long resumeSeq, boolean snapshotRequired) throws IOException {
            JsonObject payload = new JsonObject();
            payload.addProperty("protocol_version", Protocol.VERSION);
            payload.addProperty("session_id", sessionId);
            payload.addProperty("server_time", Instant.now().toString());
            payload.addProperty("heartbeat_seconds", 20);
            payload.addProperty("max_message_bytes", Protocol.MAX_MESSAGE_BYTES);
            payload.addProperty("resume_sequence", resumeSeq);
            payload.addProperty("snapshot_required", snapshotRequired);
            sendEnvelopeWithSbu(sbu, "control", "welcome", "", payload, null);
        }

        void sendAck(long sequence) throws IOException {
            sendAckWithSbu(Protocol.SBU_TAG, sequence);
        }

        void sendAckWithSbu(String sbu, long sequence) throws IOException {
            JsonObject payload = new JsonObject();
            payload.addProperty("sequence", sequence);
            sendEnvelopeWithSbu(sbu, "control", "ack", "", payload, null);
        }

        void sendEnvelope(String kind, String type, String requestId, JsonElement payload, JsonObject error) throws IOException {
            sendEnvelopeWithSbu(Protocol.SBU_TAG, kind, type, requestId, payload, error);
        }

        void sendEnvelopeWithSbu(String sbu, String kind, String type, String requestId, JsonElement payload, JsonObject error) throws IOException {
            JsonObject frame = new JsonObject();
            frame.addProperty("protocol_version", Protocol.VERSION);
            if (sbu != null) frame.addProperty("sbu", sbu);
            frame.addProperty("kind", kind);
            frame.addProperty("type", type);
            frame.addProperty("message_id", UUID.randomUUID().toString());
            if (requestId != null && !requestId.isEmpty()) frame.addProperty("request_id", requestId);
            frame.addProperty("node_id", nodeId);
            frame.addProperty("boot_id", bootId);
            frame.addProperty("sequence", seq.incrementAndGet());
            frame.addProperty("occurred_at", Instant.now().toString());
            if ("request".equals(kind)) {
                frame.addProperty("timeout_ms", 5000);
                frame.addProperty("deadline", Instant.now().plusSeconds(10).toString());
                frame.addProperty("idempotency_key", requestId);
            }
            if (payload != null) frame.add("payload", payload);
            if (error != null) frame.add("error", error);
            sendText(frame.toString());
        }

        long nextSequence() {
            return seq.incrementAndGet();
        }

        void sendText(String text) throws IOException {
            sendRawFrame(0x81, text.getBytes(StandardCharsets.UTF_8));
        }

        private void sendPong(byte[] data) throws IOException {
            sendRawFrame(0x8A, data);
        }

        private void sendRawFrame(int firstByte, byte[] payload) throws IOException {
            synchronized (writeLock) {
                out.write(firstByte);
                int len = payload.length;
                if (len < 126) {
                    out.write(len);
                } else if (len <= 65535) {
                    out.write(126);
                    out.write((len >>> 8) & 0xFF);
                    out.write(len & 0xFF);
                } else {
                    out.write(127);
                    long l = len;
                    for (int shift = 56; shift >= 0; shift -= 8) out.write((int) ((l >>> shift) & 0xFF));
                }
                out.write(payload);
                out.flush();
            }
        }

        void drop() {
            try { socket.close(); } catch (IOException ignored) { }
        }
    }

    private final ServerSocket server;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final CopyOnWriteArrayList<Socket> sockets = new CopyOnWriteArrayList<Socket>();
    final CopyOnWriteArrayList<HandshakeRequest> handshakes = new CopyOnWriteArrayList<HandshakeRequest>();
    final CopyOnWriteArrayList<JsonObject> frames = new CopyOnWriteArrayList<JsonObject>();
    private final Thread acceptThread;
    volatile Function<HandshakeRequest, Integer> httpStatusFn = req -> 101;
    volatile BiConsumer<Session, JsonObject> onFrame = (s, f) -> { };

    TestBridgeServer() throws IOException {
        this.server = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
        this.acceptThread = new Thread(this::acceptLoop, "test-bridge-accept");
        this.acceptThread.setDaemon(true);
        this.acceptThread.start();
    }

    String endpoint() {
        return "ws://127.0.0.1:" + server.getLocalPort() + "/bridge/v1";
    }

    private void acceptLoop() {
        while (!closed.get()) {
            try {
                Socket client = server.accept();
                sockets.add(client);
                Thread t = new Thread(() -> handle(client), "test-bridge-conn");
                t.setDaemon(true);
                t.start();
            } catch (IOException ignored) {
                if (closed.get()) return;
            }
        }
    }

    private void handle(Socket socket) {
        try {
            DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
            OutputStream out = socket.getOutputStream();
            HandshakeRequest req = readHandshake(in);
            if (req == null) return;
            handshakes.add(req);
            int status = httpStatusFn.apply(req);
            if (status != 101) {
                String resp = "HTTP/1.1 " + status + " Error\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
                out.write(resp.getBytes(StandardCharsets.US_ASCII));
                out.flush();
                return;
            }
            String key = req.headers.get("sec-websocket-key");
            byte[] digest = MessageDigest.getInstance("SHA-1")
                    .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.US_ASCII));
            String accept = Base64.getEncoder().encodeToString(digest);
            String headers = "HTTP/1.1 101 Switching Protocols\r\n"
                    + "Upgrade: websocket\r\n"
                    + "Connection: Upgrade\r\n"
                    + "Sec-WebSocket-Accept: " + accept + "\r\n\r\n";
            out.write(headers.getBytes(StandardCharsets.US_ASCII));
            out.flush();

            Session session = new Session(socket, out);
            while (!closed.get() && !socket.isClosed()) {
                int b0;
                try { b0 = in.readUnsignedByte(); }
                catch (EOFException eof) { break; }
                int b1 = in.readUnsignedByte();
                int opcode = b0 & 0x0F;
                boolean masked = (b1 & 0x80) != 0;
                long len = b1 & 0x7F;
                if (len == 126) len = in.readUnsignedShort();
                else if (len == 127) len = in.readLong();
                byte[] mask = new byte[4];
                if (masked) in.readFully(mask);
                byte[] payload = new byte[(int) len];
                in.readFully(payload);
                if (masked) {
                    for (int i = 0; i < payload.length; i++) payload[i] = (byte) (payload[i] ^ mask[i & 3]);
                }
                if (opcode == 0x8) {
                    session.sendRawFrame(0x88, new byte[0]);
                    break;
                } else if (opcode == 0x9) {
                    session.sendPong(payload);
                } else if (opcode == 0x1) {
                    JsonObject obj = JsonParser.parseString(new String(payload, StandardCharsets.UTF_8)).getAsJsonObject();
                    frames.add(obj);
                    if (obj.has("node_id") && session.nodeId.isEmpty()) session.nodeId = obj.get("node_id").getAsString();
                    if (obj.has("boot_id") && session.bootId.isEmpty()) session.bootId = obj.get("boot_id").getAsString();
                    onFrame.accept(session, obj);
                }
            }
        } catch (Exception ignored) {
        } finally {
            try { socket.close(); } catch (IOException ignored) { }
            sockets.remove(socket);
        }
    }

    private static HandshakeRequest readHandshake(DataInputStream in) throws IOException {
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        int match = 0;
        while (match < 4) {
            int b = in.read();
            if (b < 0) return null;
            raw.write(b);
            if ((match == 0 && b == '\r') || (match == 1 && b == '\n') || (match == 2 && b == '\r') || (match == 3 && b == '\n')) {
                match++;
            } else {
                match = (b == '\r') ? 1 : 0;
            }
        }
        String text = new String(raw.toByteArray(), StandardCharsets.US_ASCII);
        String[] lines = text.split("\r\n");
        if (lines.length == 0) return null;
        String[] requestLine = lines[0].split(" ");
        String path = requestLine.length > 1 ? requestLine[1] : "";
        Map<String, String> headers = new LinkedHashMap<String, String>();
        for (int i = 1; i < lines.length; i++) {
            int idx = lines[i].indexOf(':');
            if (idx > 0) headers.put(lines[i].substring(0, idx).trim().toLowerCase(Locale.ROOT), lines[i].substring(idx + 1).trim());
        }
        return new HandshakeRequest(path, headers);
    }

    void dropAll() {
        for (Socket s : sockets) {
            try { s.close(); } catch (IOException ignored) { }
        }
    }

    @Override public void close() throws IOException {
        closed.set(true);
        server.close();
        for (Socket s : sockets) {
            try { s.close(); } catch (IOException ignored) { }
        }
    }
}
