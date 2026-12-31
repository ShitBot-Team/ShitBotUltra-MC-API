package shitbotteam.ultra.minecraft.bridge;

import com.google.gson.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Consumer;
import java.util.function.Function;
import shitbotteam.ultra.minecraft.api.*;

/** Managed Bridge v1 client. All connection/protocol state is confined to one bounded event loop. */
public final class ManagedBridgeClient implements BridgeClient {
    private static final int MAX_PENDING = 64;
    private static final long MAX_BUFFER_BYTES = 8L * 1024 * 1024;
    private static final long MAX_TRANSPORT_BYTES = 6L * 1024 * 1024;
    private final ClientOptions options;
    private final String bootId = UUID.randomUUID().toString();
    private final AtomicBoolean started = new AtomicBoolean(), stopping = new AtomicBoolean();
    private final AtomicBoolean connectDue = new AtomicBoolean(), readyScheduled = new AtomicBoolean();
    private final Object admission = new Object();
    private final AtomicLong receivedBytes = new AtomicLong(), queuedBytes = new AtomicLong();
    private final ArrayBlockingQueue<Runnable> tasks = new ArrayBlockingQueue<Runnable>(256);
    private final Semaphore wake = new Semaphore(0), operations = new Semaphore(128);
    private final Thread loop = ClientThreads.factory("bridge").newThread(this::run);
    private final ScheduledThreadPoolExecutor timers = new ScheduledThreadPoolExecutor(1, ClientThreads.factory("deadlines"));
    private final ThreadPoolExecutor completions = ClientThreads.pool("callbacks", 2, 256);
    private final ThreadPoolExecutor diagnostics = ClientThreads.pool("status", 1, 32);
    private final ThreadPoolExecutor snapshots = ClientThreads.pool("snapshots", 1, 2);
    private final CopyOnWriteArrayList<Consumer<ConnectionStatus>> listeners = new CopyOnWriteArrayList<Consumer<ConnectionStatus>>();
    private final CompletableFuture<ConnectionStatus> ready = new CompletableFuture<ConnectionStatus>();
    private final CompletableFuture<Void> closed = new CompletableFuture<Void>();
    private volatile ConnectionStatus status = new ConnectionStatus(ConnectionState.NEW, "", 0, null, "", "", CompatibilityInfo.unknown(Protocol.API_VERSION));
    private volatile Attempt current;
    private SocketTransport transport;
    private ActionDispatcher actions;
    private long nextEpoch, sequence, lastAck, highestEventSequence;
    private int reconnectAttempt;
    private int negotiatedProtocolVersion = Protocol.VERSION;
    private int effectiveMaxMessageBytes = Protocol.MAX_MESSAGE_BYTES;
    private CompatibilityInfo currentCompatibility = CompatibilityInfo.unknown(Protocol.API_VERSION);
    private boolean failed;
    private String failureCode = "";
    private String failureMessage = "";
    private ScheduledFuture<?> reconnect;
    private final Map<String, Call> calls = new LinkedHashMap<String, Call>();
    private final NavigableMap<Long, Event> sent = new TreeMap<Long, Event>();
    private final Deque<Event> buffered = new ArrayDeque<Event>();
    private final List<Event> coveredBySnapshot = new ArrayList<Event>();
    private int eventCount;
    private long callBytes, eventBytes;

    private static final class Loss {
        final String code;
        final String message;
        final boolean permanent;
        Loss(String code, String message, boolean permanent) { this.code = code; this.message = message; this.permanent = permanent; }
    }
    private static final class Attempt {
        final long epoch;
        final AtomicReference<Loss> loss = new AtomicReference<Loss>();
        volatile SocketTransport.BridgeSocket socket;
        long incoming;
        boolean snapshotSubmitted;
        ScheduledFuture<?> timer;
        Attempt(long epoch) { this.epoch = epoch; }
    }
    private static final class Call {
        final CompletableFuture<JsonData> future;
        final String id, type;
        final int bytes;
        final long expires;
        ScheduledFuture<?> timer;
        Call(CompletableFuture<JsonData> future, String id, String type, int bytes, long expires) {
            this.future = future; this.id = id; this.type = type; this.bytes = bytes;
            this.expires = expires;
        }
    }
    private static final class Event {
        final CompletableFuture<EventReceipt> future; // null for the internal recovery snapshot
        final String type;
        final JsonElement payload;
        final int bytes;
        final boolean recovery;
        long sequence;
        ScheduledFuture<?> timer;
        boolean finished;
        final long expires;
        Event(CompletableFuture<EventReceipt> future, String type, JsonElement payload, int bytes, boolean recovery, long expires) {
            this.future = future; this.type = type; this.payload = payload; this.bytes = bytes; this.recovery = recovery;
            this.expires = expires;
        }
        boolean membership() { return type.equals("player.joined") || type.equals("player.left") || type.equals("players.snapshot"); }
    }

    public ManagedBridgeClient(ClientOptions options) {
        this.options = Objects.requireNonNull(options, "options");
        timers.setRemoveOnCancelPolicy(true);
        timers.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        timers.setContinueExistingPeriodicTasksAfterShutdownPolicy(false);
        if (options.statusListener != null) onStatus(options.statusListener);
    }

    @Override public IdentityMode identityMode() { return options.identityMode; }
    @Override public Duration requestTimeout() { return options.requestTimeout; }
    @Override public String nodeId() { return options.nodeId; }
    @Override public String networkId() { return options.networkId; }
    @Override public String serverId() { return options.serverId; }
    @Override public CompletableFuture<ConnectionStatus> start() {
        if (started.compareAndSet(false, true)) loop.start();
        return ready;
    }
    @Override public ConnectionStatus status() { return status; }
    @Override public CompletableFuture<Void> whenClosed() { return closed; }
    @Override public Subscription onStatus(Consumer<ConnectionStatus> listener) {
        Objects.requireNonNull(listener, "listener");
        synchronized (listeners) {
            if (stopping.get()) throw new IllegalStateException("Client is closed");
            if (listeners.size() >= 32) throw new IllegalStateException("At most 32 status subscribers");
            listeners.add(listener);
        }
        return () -> listeners.remove(listener);
    }
    @Override public void close() {
        synchronized (admission) { stopping.set(true); }
        Attempt a = current;
        if (a != null && a.socket != null) a.socket.cancel();
        if (started.compareAndSet(false, true)) loop.start();
        wake.release();
    }

    private void run() {
        try {
            if (!stopping.get()) {
                transport = new SocketTransport();
                actions = new ActionDispatcher(options, timers, new ActionDispatcher.Host() {
                    @Override public boolean post(Runnable action) { return ManagedBridgeClient.this.post(action); }
                    @Override public void reply(long epoch, String type, String id, JsonElement value, String code, String message) { replyAction(epoch, type, id, value, code, message); }
                });
                connect();
            }
            while (!stopping.get()) {
                wake.acquire();
                if (stopping.get()) break;
                if (connectDue.getAndSet(false) && current == null) connect();
                Attempt a = current;
                if (a != null) {
                    Loss loss = a.loss.getAndSet(null);
                    if (loss != null) disconnect(a, loss.code, loss.message, loss.permanent);
                }
                if (stopping.get()) break;
                Runnable task = tasks.poll();
                if (task != null) {
                    try { task.run(); }
                    catch (RuntimeException invalid) {
                        Attempt active = current;
                        if (active != null) disconnect(active, "INVALID_RESPONSE", "Received invalid Bridge frame or payload", true);
                        else fail("INTERNAL_ERROR", "Internal client error");
                    }
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (Throwable fatal) {
            failed = true; failureCode = "INTERNAL_ERROR"; failureMessage = "Internal client error";
        } finally {
            synchronized (admission) { stopping.set(true); }
            Attempt a = current; current = null;
            if (a != null && a.socket != null) a.socket.cancel();
            if (reconnect != null) reconnect.cancel(false);
            if (actions != null) actions.close();
            timers.shutdownNow(); snapshots.shutdownNow();
            if (transport != null) transport.close();
            failOutstanding("CLIENT_CLOSED");
            // Tasks accepted before close must settle their futures too. They see
            // stopping=true and cannot reconnect or write to a later socket.
            Runnable task;
            while ((task = tasks.poll()) != null) {
                try { task.run(); } catch (RuntimeException ignored) { }
            }
            failOutstanding("CLIENT_CLOSED");
            String termCode = failed ? failureCode : "";
            String termMessage = failed ? failureMessage : "";
            change(failed ? ConnectionState.FAILED : ConnectionState.CLOSED, "", null, termCode, termMessage, currentCompatibility);
            final boolean completeReady = readyScheduled.compareAndSet(false, true);
            final BridgeException terminalError = failed
                    ? error(failureCode, failureMessage)
                    : error("CLIENT_CLOSED");
            listeners.clear();
            diagnostics.shutdownNow();
            notifyTask(() -> {
                try {
                    if (completeReady) ready.completeExceptionally(terminalError);
                } finally {
                    closed.complete(null);
                }
            });
            completions.shutdown();
        }
    }

    private boolean post(Runnable task) {
        synchronized (admission) {
            if (stopping.get()) return false;
            if (!tasks.offer(task)) {
                Attempt a = current;
                if (a != null) lost(a, "BUSY", "Client protocol task queue is full", false);
                return false;
            }
            wake.release(); return true;
        }
    }
    private void lost(Attempt a, String code, String message, boolean permanent) {
        if (a == current && !stopping.get()) {
            a.loss.compareAndSet(null, new Loss(code, message, permanent));
            if (a.socket != null) a.socket.cancel();
            wake.release();
        }
    }
    private void lost(Attempt a, String code, boolean permanent) {
        lost(a, code, "", permanent);
    }
    private void connect() {
        if (stopping.get()) return;
        Attempt a = new Attempt(++nextEpoch); current = a;
        negotiatedProtocolVersion = Protocol.VERSION;
        effectiveMaxMessageBytes = Protocol.MAX_MESSAGE_BYTES;
        currentCompatibility = CompatibilityInfo.unknown(Protocol.API_VERSION);
        change(ConnectionState.CONNECTING, "", null, "", "", currentCompatibility);
        a.timer = timers.schedule(() -> lost(a, "DEADLINE_EXCEEDED", "Connection handshake timed out", false), 10, TimeUnit.SECONDS);
        try {
            a.socket = transport.connect(options, new SocketTransport.Listener() {
                @Override public void opened(SocketTransport.BridgeSocket socket) {
                    a.socket = socket;
                    if (!post(() -> ManagedBridgeClient.this.opened(a))) socket.cancel();
                }
                @Override public void text(String message) {
                    int size = message.getBytes(StandardCharsets.UTF_8).length;
                    if (receivedBytes.addAndGet(size) > MAX_BUFFER_BYTES) { receivedBytes.addAndGet(-size); ManagedBridgeClient.this.lost(a, "BUSY", "Inbound receive buffer is full", false); return; }
                    if (!post(() -> {
                        try { if (!stopping.get() && a == current) receive(a, message); }
                        finally { receivedBytes.addAndGet(-size); }
                    })) receivedBytes.addAndGet(-size);
                }
                @Override public void lost(String code, String message, boolean permanent) { ManagedBridgeClient.this.lost(a, code, message, permanent); }
            });
        } catch (RuntimeException invalidCredential) { disconnect(a, "INVALID_CREDENTIAL_OR_OPTIONS", "Node credential or client options are invalid", true); }
    }
    private void opened(Attempt a) {
        if (stopping.get() || a != current) { if (a.socket != null) a.socket.cancel(); return; }
        change(ConnectionState.HANDSHAKING, "", null, "", "", currentCompatibility);
        JsonObject hello = ProtocolNegotiator.buildHello(options, bootId);
        send(a, Wire.envelope(Protocol.VERSION, options, bootId, 0, "control", "hello", "", hello));
    }
    private void receive(Attempt a, String source) {
        if (status.state() == ConnectionState.HANDSHAKING) {
            JsonObject frame = Wire.decodeHandshakeEnvelope(source, options.nodeId, bootId);
            long seq = Wire.integer(frame, "sequence", 1, Protocol.MAX_SEQUENCE);
            if (seq <= a.incoming) throw Wire.invalid();
            a.incoming = seq;
            String kind = Wire.string(frame, "kind"), type = Wire.string(frame, "type");
            if (kind.equals("control") && type.equals("handshake.rejected")) {
                ProtocolNegotiator.RejectedHandshake rejected = ProtocolNegotiator.parseHandshakeRejected(frame, options.adapterVersion);
                currentCompatibility = rejected.compatibility;
                disconnect(a, rejected.code, rejected.message, true);
                return;
            }
            int frameVersion = (int) Wire.integer(frame, "protocol_version", 1, 9999);
            if (!ProtocolNegotiator.supports(frameVersion)) {
                CompatibilityInfo incompat = ProtocolNegotiator.incompatibleProtocolVersion(frameVersion, options.adapterVersion);
                currentCompatibility = incompat;
                disconnect(a, "INCOMPATIBLE_VERSION", incompat.message(), true);
                return;
            }
            if (!kind.equals("control") || !type.equals("welcome")) throw Wire.invalid();
            welcome(a, frameVersion, Wire.object(frame.get("payload")));
            return;
        }
        JsonObject frame = Wire.decodeEnvelope(source, options.nodeId, bootId, negotiatedProtocolVersion);
        long seq = Wire.integer(frame, "sequence", 1, Protocol.MAX_SEQUENCE);
        if (seq <= a.incoming) throw Wire.invalid();
        a.incoming = seq;
        String kind = Wire.string(frame, "kind"), type = Wire.string(frame, "type");
        if (kind.equals("control")) {
            if (type.equals("ack")) acknowledge(a, Wire.object(frame.get("payload")));
            else if (type.equals("snapshot.required")) disconnect(a, "SNAPSHOT_REQUIRED", "Core requested a fresh online player snapshot", false);
            else if (type.equals("event.rejected")) {
                JsonObject rej = Wire.optionalObject(frame, "payload");
                String code = rej != null ? Wire.optionalLenientString(rej, "code") : "";
                String msg = code.isEmpty() ? "Event rejected by Core" : "Event rejected by Core: " + ProtocolNegotiator.cleanMessage(code, "REJECTED");
                disconnect(a, "EVENT_REJECTED", msg, true);
            } else if (type.equals("compat.status")) {
                JsonObject payload = Wire.optionalObject(frame, "payload");
                if (payload != null) {
                    currentCompatibility = ProtocolNegotiator.parseCompatStatus(payload, negotiatedProtocolVersion, options.adapterVersion);
                    ConnectionStatus cur = status;
                    change(cur.state(), cur.sessionId(), cur.retryAt(), cur.errorCode(), cur.errorMessage(), currentCompatibility);
                }
            } else throw Wire.invalid();
        } else if (kind.equals("response")) response(frame);
        else if (kind.equals("request")) actions.receive(a.epoch, frame);
        else if (kind.equals("event")) {
            // Forward-compatibility: ignore unknown informational server events without dropping the session.
        } else throw Wire.invalid();
    }
    private void welcome(Attempt a, int protocolVersion, JsonObject value) {
        ProtocolNegotiator.NegotiatedWelcome w = ProtocolNegotiator.parseWelcome(protocolVersion, value, options);
        negotiatedProtocolVersion = w.protocolVersion;
        effectiveMaxMessageBytes = w.maxMessageBytes;
        currentCompatibility = w.compatibility;
        if (currentCompatibility.status() == CompatibilityInfo.Status.INCOMPATIBLE) {
            String msg = currentCompatibility.message().isEmpty()
                    ? "Core reported this client version is incompatible; please update ShitBotUltra-MC-API and your plugin."
                    : currentCompatibility.message();
            disconnect(a, "INCOMPATIBLE_VERSION", msg, true);
            return;
        }
        sequence = Math.max(sequence, w.resumeSequence);
        if (sequence >= Protocol.MAX_SEQUENCE) { disconnect(a, "SESSION_EXPIRED", "Sequence space exhausted", true); return; }
        lastAck = 0; highestEventSequence = 0;
        if (a.timer != null) a.timer.cancel(false);
        if (!w.snapshotRequired) { becameReady(w.sessionId); return; }
        if (options.snapshots == null) { disconnect(a, "SNAPSHOT_PROVIDER_REQUIRED", "Session authority node requires a SnapshotProvider", true); return; }
        change(ConnectionState.SYNCHRONIZING, w.sessionId, null, "", "", currentCompatibility);
        a.timer = timers.schedule(() -> lost(a, "SNAPSHOT_TIMEOUT", "Online snapshot handoff timed out", false), 15, TimeUnit.SECONDS);
        AtomicBoolean completed = new AtomicBoolean();
        SnapshotSink sink = new SnapshotSink() {
            @Override public boolean isCancelled() { return stopping.get() || current != a || completed.get(); }
            @Override public void submit(Collection<Player> players) {
                if (isCancelled() || !completed.compareAndSet(false, true)) return;
                try {
                    for (Player p : players) checkPlayer(p);
                    JsonElement data = Wire.object(Payloads.players(players));
                    if (!post(() -> submitSnapshot(a, data))) lost(a, "BUSY", "Protocol task queue is full", false);
                } catch (RuntimeException invalid) { lost(a, "INVALID_SNAPSHOT", "Submitted online player snapshot is invalid", true); }
            }
            @Override public void fail() { if (completed.compareAndSet(false, true)) lost(a, "SNAPSHOT_FAILED", "Platform snapshot capture failed", false); }
        };
        try {
            snapshots.execute(() -> {
                if (sink.isCancelled()) return;
                try { options.snapshots.capture(sink); } catch (Throwable failure) { sink.fail(); }
            });
        } catch (RejectedExecutionException busy) { lost(a, "BUSY", "Snapshot executor is busy", false); }
    }

    private void submitSnapshot(Attempt a, JsonElement payload) {
        if (stopping.get() || a != current || status.state() != ConnectionState.SYNCHRONIZING || a.snapshotSubmitted) return;
        a.snapshotSubmitted = true;
        for (Iterator<Event> it = buffered.iterator(); it.hasNext();) {
            Event e = it.next();
            if (e.membership()) { it.remove(); coveredBySnapshot.add(e); }
        }
        Event snapshot = new Event(null, "players.snapshot", payload, 0, true, 0);
        transmitEvent(a, snapshot);
        for (Event e : coveredBySnapshot) e.sequence = snapshot.sequence;
    }
    private void acknowledge(Attempt a, JsonObject value) {
        long ack = Wire.integer(value, "sequence", 0, Protocol.MAX_SEQUENCE);
        if (ack == lastAck) return;
        if (ack < lastAck || ack > highestEventSequence || !sent.containsKey(ack)) throw Wire.invalid();
        lastAck = ack;
        List<Event> done = new ArrayList<Event>(sent.headMap(ack, true).values());
        for (Event event : done) {
            if (!event.recovery && System.nanoTime() - event.expires >= 0) { disconnect(a, "ACK_TIMEOUT", false); return; }
        }
        sent.headMap(ack, true).clear();
        for (Event event : done) {
            if (event.recovery) {
                if (a.timer != null) a.timer.cancel(false);
                for (Event covered : coveredBySnapshot) finishEvent(covered, ack, null);
                coveredBySnapshot.clear();
                becameReady(status.sessionId());
            } else finishEvent(event, ack, null);
        }
        if (status.state() == ConnectionState.READY) {
            while (!buffered.isEmpty() && a == current && !stopping.get()) {
                Event e = buffered.removeFirst();
                if (!e.finished) transmitEvent(a, e);
            }
        }
    }
    private void becameReady(String sessionId) {
        reconnectAttempt = 0;
        change(ConnectionState.READY, sessionId, null, "", "", currentCompatibility);
        ConnectionStatus initial = status;
        if (readyScheduled.compareAndSet(false, true)) notifyTask(() -> ready.complete(initial));
    }

    @Override public CompletableFuture<JsonData> request(String type, JsonData payload, Duration timeout) {
        Protocol.id(type, "request type");
        Protocol.text(type, "request type", 128);
        long millis = timeoutMillis(timeout);
        JsonElement body = Wire.object(payload);
        int bytes = payload.source().getBytes(StandardCharsets.UTF_8).length;
        long expires = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis);
        CompletableFuture<JsonData> future = operation();
        if (future.isDone()) return future;
        Attempt submittedOn = current;
        if (!reserveQueued(bytes)) { rejectSubmission(future, "BUSY"); return future; }
        if (!post(() -> {
            queuedBytes.addAndGet(-bytes);
            if (stopping.get() || submittedOn == null || submittedOn != current || status.state() != ConnectionState.READY) { settle(future, null, error("NODE_OFFLINE")); return; }
            long remainingNanos = expires - System.nanoTime();
            if (remainingNanos <= 0 || future.isCancelled()) { settle(future, null, error("DEADLINE_EXCEEDED")); return; }
            long remaining = Math.min(30_000L, Math.max(1L, (remainingNanos + 999_999L) / 1_000_000L));
            if (calls.size() >= MAX_PENDING || callBytes + bytes > MAX_BUFFER_BYTES) { settle(future, null, error("BUSY")); return; }
            Attempt a = current;
            String id = UUID.randomUUID().toString();
            JsonObject frame = nextFrame("request", type, id, body);
            frame.addProperty("timeout_ms", remaining); frame.addProperty("deadline", Instant.now().plusMillis(remaining).toString());
            String encoded = encodeFrame(frame);
            if (encoded == null) { settle(future, null, error("INVALID_INPUT")); return; }
            Call call = new Call(future, id, type, bytes, expires);
            calls.put(id, call); callBytes += bytes;
            call.timer = timers.schedule(() -> post(() -> finishCall(id, null, error("RESULT_UNKNOWN"))), remaining, TimeUnit.MILLISECONDS);
            if (!sendEncoded(a, encoded)) finishCall(id, null, error("RESULT_UNKNOWN"));
        })) { queuedBytes.addAndGet(-bytes); rejectSubmission(future, stopping.get() ? "CLIENT_CLOSED" : "BUSY"); }
        return future;
    }
    private void response(JsonObject frame) {
        String id = Protocol.id(Wire.string(frame, "request_id"), "request ID");
        Call call = calls.get(id);
        if (call == null) return;
        if (System.nanoTime() - call.expires >= 0) { finishCall(id, null, error("RESULT_UNKNOWN")); return; }
        if (!Wire.string(frame, "type").equals(call.type)) { finishCall(id, null, error("RESULT_UNKNOWN")); return; }
        if (frame.has("error") && !frame.get("error").isJsonNull()) {
            JsonObject remote = Wire.object(frame.get("error"));
            BridgeException err = new BridgeException(Wire.string(remote, "code"), Wire.string(remote, "message"));
            finishCall(id, null, err);
        } else finishCall(id, Wire.data(frame.get("payload")), null);
    }
    private void finishCall(String id, JsonData data, BridgeException error) {
        Call call = calls.remove(id);
        if (call == null) return;
        callBytes -= call.bytes;
        if (call.timer != null) call.timer.cancel(false);
        settle(call.future, data, error);
    }

    private CompletableFuture<EventReceipt> event(String type, JsonData payload) {
        JsonElement body = Wire.object(payload);
        int bytes = payload.source().getBytes(StandardCharsets.UTF_8).length;
        long expires = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        CompletableFuture<EventReceipt> future = operation();
        if (future.isDone()) return future;
        Attempt submittedOn = current;
        if (!reserveQueued(bytes)) { rejectSubmission(future, "BUSY"); return future; }
        if (!post(() -> {
            queuedBytes.addAndGet(-bytes);
            ConnectionState state = status.state();
            if (stopping.get() || submittedOn == null || submittedOn != current || (state != ConnectionState.READY && state != ConnectionState.SYNCHRONIZING)) { settle(future, null, error("NODE_OFFLINE")); return; }
            if (future.isCancelled()) { settle(future, null, error("CANCELED")); return; }
            long remaining = expires - System.nanoTime();
            if (remaining <= 0) { settle(future, null, error("DEADLINE_EXCEEDED")); return; }
            if (eventCount >= MAX_PENDING || eventBytes + bytes > MAX_BUFFER_BYTES) { settle(future, null, error("BUSY")); return; }
            Event e = new Event(future, type, body, bytes, false, expires); eventCount++; eventBytes += bytes;
            e.timer = timers.schedule(() -> post(() -> expireEvent(e)), remaining, TimeUnit.NANOSECONDS);
            if (state == ConnectionState.SYNCHRONIZING) buffered.addLast(e);
            else transmitEvent(current, e);
        })) { queuedBytes.addAndGet(-bytes); rejectSubmission(future, stopping.get() ? "CLIENT_CLOSED" : "BUSY"); }
        return future;
    }
    private void transmitEvent(Attempt a, Event e) {
        if (!e.recovery && (System.nanoTime() - e.expires >= 0 || e.future.isCancelled())) {
            finishEvent(e, 0, error(e.future.isCancelled() ? "CANCELED" : "DEADLINE_EXCEEDED"));
            return;
        }
        if (sequence >= Protocol.MAX_SEQUENCE) { finishEvent(e, 0, error("SESSION_EXPIRED")); fail("SESSION_EXPIRED"); return; }
        JsonObject frame = nextFrame("event", e.type, "", e.payload);
        String encoded = encodeFrame(frame);
        if (encoded == null) {
            finishEvent(e, 0, error("INVALID_INPUT"));
            return;
        }
        e.sequence = sequence; highestEventSequence = sequence; sent.put(e.sequence, e);
        if (!sendEncoded(a, encoded)) disconnect(a, "NODE_OFFLINE", false);
    }
    private void expireEvent(Event e) {
        if (e.finished) return;
        buffered.remove(e); coveredBySnapshot.remove(e);
        finishEvent(e, 0, error(e.sequence == 0 ? "DEADLINE_EXCEEDED" : "RESULT_UNKNOWN"));
        if (e.sequence != 0 && current != null) disconnect(current, "ACK_TIMEOUT", false);
    }
    private void finishEvent(Event e, long ack, BridgeException error) {
        if (e.finished || e.recovery) return;
        e.finished = true; eventCount--; eventBytes -= e.bytes;
        if (e.timer != null) e.timer.cancel(false);
        settle(e.future, error == null ? new EventReceipt(ack) : null, error);
    }

    @Override public CompletableFuture<LoginDecision> authorize(Player player, Duration timeout) {
        checkPlayer(player);
        return map(request("login.authorize", Payloads.playerRequest(player), timeout), Payloads::login);
    }
    @Override public CompletableFuture<BindingStatus> binding(String name, Duration timeout) {
        new Player(name, "", IdentityMode.OFFLINE);
        JsonObject request = new JsonObject(); request.addProperty("name", name);
        return map(request("binding.get", Wire.data(request), timeout), Payloads::binding);
    }
    @Override public CompletableFuture<EventReceipt> chat(ChatMessage message) { checkPlayer(message.player()); return event("chat.message", Payloads.chat(message)); }
    @Override public CompletableFuture<EventReceipt> joined(Player player) { checkPlayer(player); return event("player.joined", Payloads.playerRequest(player)); }
    @Override public CompletableFuture<EventReceipt> left(Player player) { checkPlayer(player); return event("player.left", Payloads.playerRequest(player)); }
    @Override public CompletableFuture<EventReceipt> players(Collection<Player> players) {
        for (Player player : players) checkPlayer(player);
        return event("players.snapshot", Payloads.players(players));
    }
    @Override public CompletableFuture<EventReceipt> inventory(InventorySnapshot snapshot) { checkPlayer(snapshot.player()); return event("inventory.snapshot", Payloads.inventory(snapshot)); }
    @Override public CompletableFuture<EventReceipt> telemetry(ServerPerformance performance) {
        Objects.requireNonNull(performance, "performance");
        return event("server.telemetry", Payloads.performance(performance));
    }
    @Override public CompletableFuture<EventReceipt> serverReady() { return event("server.ready", JsonData.emptyObject()); }
    private void checkPlayer(Player player) {
        if (player.identityMode() != options.identityMode) throw new IllegalArgumentException("Player mode differs from the configured network");
    }

    private JsonObject nextFrame(String kind, String type, String requestId, JsonElement payload) {
        if (sequence >= Protocol.MAX_SEQUENCE) { fail("SESSION_EXPIRED", "Sequence space exhausted"); throw error("SESSION_EXPIRED"); }
        return Wire.envelope(negotiatedProtocolVersion, options, bootId, ++sequence, kind, type, requestId, payload);
    }
    static String encodeFrame(JsonObject frame) {
        return encodeFrame(frame, Protocol.MAX_MESSAGE_BYTES);
    }
    static String encodeFrame(JsonObject frame, int maxBytes) {
        String text = frame.toString();
        return text.getBytes(StandardCharsets.UTF_8).length > maxBytes ? null : text;
    }
    private boolean send(Attempt a, JsonObject frame) {
        String encoded = encodeFrame(frame, effectiveMaxMessageBytes);
        if (encoded == null) { lost(a, "INVALID_INPUT", "Outbound Bridge frame exceeds negotiated size limit", true); return false; }
        return sendEncoded(a, encoded);
    }
    private boolean sendEncoded(Attempt a, String text) {
        if (stopping.get() || a == null || a != current || a.socket == null) return false;
        int bytes = text.getBytes(StandardCharsets.UTF_8).length;
        if (a.socket.queueSize() + bytes > MAX_TRANSPORT_BYTES || !a.socket.send(text)) { lost(a, "BUSY", "WebSocket outbound queue limit reached", false); return false; }
        return true;
    }
    private void replyAction(long epoch, String type, String id, JsonElement payload, String code, String message) {
        Attempt a = current;
        if (stopping.get() || a == null || a.epoch != epoch) return;
        if (sequence >= Protocol.MAX_SEQUENCE) { fail("SESSION_EXPIRED", "Sequence space exhausted"); return; }
        JsonObject frame = nextFrame("response", type, id, code == null ? payload : null);
        if (code != null) {
            String safeMessage = message != null && !message.isEmpty() ? message : "Game action was not confirmed: " + code;
            JsonObject err = new JsonObject(); err.addProperty("code", code); err.addProperty("message", safeMessage); frame.add("error", err);
        }
        String encoded = encodeFrame(frame, effectiveMaxMessageBytes);
        if (encoded == null) {
            if (sequence >= Protocol.MAX_SEQUENCE) { fail("SESSION_EXPIRED", "Sequence space exhausted"); return; }
            JsonObject errFrame = nextFrame("response", type, id, null);
            JsonObject err = new JsonObject(); err.addProperty("code", "INVALID_INPUT"); err.addProperty("message", "Game action response exceeds message size limit"); errFrame.add("error", err);
            encoded = encodeFrame(errFrame, effectiveMaxMessageBytes);
            if (encoded == null) return;
        }
        if (!sendEncoded(a, encoded)) disconnect(a, "NODE_OFFLINE", "Failed to write action response", false);
    }
    private void disconnect(Attempt a, String code, boolean permanent) {
        disconnect(a, code, "", permanent);
    }
    private void disconnect(Attempt a, String code, String message, boolean permanent) {
        if (a == null || a != current) return;
        current = null;
        if (a.socket != null) a.socket.cancel();
        if (a.timer != null) a.timer.cancel(false);
        if (actions != null) actions.disconnected(a.epoch);
        failOutstanding("RESULT_UNKNOWN");
        if (permanent) { fail(code, message); return; }
        if (stopping.get()) return;
        reconnectAttempt = Math.min(reconnectAttempt + 1, 20);
        long base = Math.min(30000, 1000L << Math.min(reconnectAttempt - 1, 5));
        long delay = base + ThreadLocalRandom.current().nextLong(Math.max(1, base / 4));
        change(ConnectionState.BACKOFF, "", Instant.now().plusMillis(delay), code, message, currentCompatibility);
        reconnect = timers.schedule(() -> { connectDue.set(true); wake.release(); }, delay, TimeUnit.MILLISECONDS);
    }
    private void fail(String code) {
        fail(code, "");
    }
    private void fail(String code, String message) {
        if (!failed) { failed = true; failureCode = code; failureMessage = message == null ? "" : message; }
        synchronized (admission) { stopping.set(true); }
        wake.release();
    }
    private void failOutstanding(String code) {
        for (String id : new ArrayList<String>(calls.keySet())) finishCall(id, null, error(code));
        Set<Event> all = new LinkedHashSet<Event>(); all.addAll(sent.values()); all.addAll(buffered); all.addAll(coveredBySnapshot);
        sent.clear(); buffered.clear(); coveredBySnapshot.clear();
        for (Event event : all) finishEvent(event, 0, error(event.sequence == 0 ? "NODE_OFFLINE" : code));
    }
    private void change(ConnectionState state, String sessionId, Instant retryAt, String code, String message, CompatibilityInfo compat) {
        ConnectionStatus next = new ConnectionStatus(state, sessionId, reconnectAttempt, retryAt, code, message, compat); status = next;
        if (listeners.isEmpty()) return;
        // Diagnostics are best-effort; slow listeners cannot block protocol I/O.
        try { diagnostics.execute(() -> { for (Consumer<ConnectionStatus> listener : listeners) { try { listener.accept(next); } catch (Throwable ignored) { } } }); }
        catch (RejectedExecutionException ignored) { }
    }
    private <T> CompletableFuture<T> operation() {
        CompletableFuture<T> result = new CompletableFuture<T>();
        if (!started.get() || stopping.get() || !operations.tryAcquire()) result.completeExceptionally(error(stopping.get() ? "CLIENT_CLOSED" : !started.get() ? "NODE_OFFLINE" : "BUSY"));
        return result;
    }
    private <T> void settle(CompletableFuture<T> future, T value, BridgeException error) {
        notifyTask(() -> {
            try { if (error == null) future.complete(value); else future.completeExceptionally(error); }
            finally { operations.release(); }
        });
    }
    private boolean reserveQueued(int bytes) {
        if (queuedBytes.addAndGet(bytes) <= MAX_BUFFER_BYTES) return true;
        queuedBytes.addAndGet(-bytes); return false;
    }
    // Rejection occurs before this newly created future is returned to its caller,
    // so no user continuation can run inline here or race executor shutdown.
    private <T> void rejectSubmission(CompletableFuture<T> future, String code) {
        future.completeExceptionally(error(code)); operations.release();
    }
    private void notifyTask(Runnable task) {
        try { completions.execute(task); }
        catch (RejectedExecutionException full) { task.run(); }
    }
    private static BridgeException error(String code) { return new BridgeException(code, "Bridge operation did not complete: " + code); }
    private static BridgeException error(String code, String message) {
        return new BridgeException(code, message != null && !message.isEmpty() ? message : "Bridge operation did not complete: " + code);
    }
    private static long timeoutMillis(Duration timeout) {
        Objects.requireNonNull(timeout, "timeout");
        if (timeout.compareTo(Duration.ofMillis(1)) < 0 || timeout.compareTo(Duration.ofSeconds(30)) > 0) throw new IllegalArgumentException("Timeout must be 1 ms to 30 seconds");
        return timeout.toMillis();
    }
    private static <A, B> CompletableFuture<B> map(CompletableFuture<A> source, Function<A, B> mapper) {
        CompletableFuture<B> result = source.thenApply(mapper);
        result.whenComplete((value, error) -> { if (result.isCancelled()) source.cancel(false); });
        return result;
    }
}
