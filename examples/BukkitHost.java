package example.myplugin;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import shitbotteam.ultra.minecraft.api.*;

/** Host plugin example for ordinary Bukkit scheduling; not a Folia adapter. Not built in this library. */
public final class BukkitHost extends JavaPlugin implements Listener {
    private BridgeClient bridge;
    private boolean authority;
    private boolean loginGate;

    @Override public void onEnable() {
        // The host supplies config.yml and plugin.yml. These IDs and roles must match Core.
        saveDefaultConfig();
        authority = getConfig().getBoolean("session-authority", false);
        loginGate = getConfig().getBoolean("login-gate", false);
        IdentityMode mode = IdentityMode.fromWire(getConfig().getString("identity-mode", "offline"));
        bridge = BridgeClient.builder()
                .endpoint(getConfig().getString("core-endpoint", "ws://127.0.0.1:17880/bridge/v1"))
                .node(getConfig().getString("node-id"))
                .network(getConfig().getString("network-id"))
                .server(getConfig().getString("server-id"))
                .identityMode(mode)
                .token(getConfig().getString("node-token"))
                .platform("bukkit")
                .adapterVersion(getDescription().getVersion())
                .minecraftVersion(Bukkit.getBukkitVersion())
                .snapshots(this::captureSnapshot)
                .onChat((message, cancellation) -> gameTask(cancellation, () -> {
                    // broadcastMessage does not create a native player chat event.
                    Bukkit.broadcastMessage(message.text());
                    return null;
                }))
                .onKick((request, cancellation) -> gameTask(cancellation, () -> {
                    org.bukkit.entity.Player target = findPlayer(request.player());
                    if (target == null) throw new ActionRejectedException("NOT_FOUND");
                    target.kickPlayer(request.reason());
                    return null;
                }))
                .onCommand((request, cancellation) -> gameTask(cancellation, () -> {
                    if (!Bukkit.dispatchCommand(Bukkit.getConsoleSender(), request.command())) {
                        throw new IllegalStateException("Game command was not confirmed");
                    }
                    return null;
                }))
                .onPasswordReset((request, cancellation) -> gameTask(cancellation, () -> {
                    Plugin authPlugin = Bukkit.getPluginManager().getPlugin("AuthMe");
                    if (authPlugin == null || !authPlugin.isEnabled()) {
                        throw new ActionRejectedException("UNSUPPORTED_CAPABILITY", "AuthMe is not installed or enabled");
                    }
                    // EasyBot-style sub-server AuthMe API flow on the main thread; never log temporaryPassword.
                    return applyAuthMePassword(
                            authPlugin, request.player(), request.temporaryPassword(), request.requireForceChange(), true);
                }))
                .onPasswordChange((request, cancellation) -> gameTask(cancellation, () -> {
                    Plugin authPlugin = Bukkit.getPluginManager().getPlugin("AuthMe");
                    if (authPlugin == null || !authPlugin.isEnabled()) {
                        throw new ActionRejectedException("UNSUPPORTED_CAPABILITY", "AuthMe is not installed or enabled");
                    }
                    // Never log newPassword.
                    return applyAuthMePassword(
                            authPlugin, request.player(), request.newPassword(), false, false);
                }))
                .onStatus(state -> {
                    if (state.state() == ConnectionState.FAILED && "INCOMPATIBLE_VERSION".equals(state.errorCode())) {
                        getLogger().severe("Core 与当前插件版本不兼容，请更新：" + state.errorMessage()
                                + (state.compatibility().updateUrl().isEmpty() ? "" : " " + state.compatibility().updateUrl()));
                        return;
                    }
                    if (state.state() == ConnectionState.READY && state.compatibility().needsUpdate()) {
                        getLogger().warning("检测到 MC API 可更新：" + state.compatibility().message()
                                + (state.compatibility().updateUrl().isEmpty() ? "" : " " + state.compatibility().updateUrl()));
                        return;
                    }
                    getLogger().info("Core: " + state.state() + " " + state.errorCode()
                            + (state.errorMessage().isEmpty() ? "" : " (" + state.errorMessage() + ")"));
                })
                .connect();
        Bukkit.getPluginManager().registerEvents(this, this);
        observe(bridge.start().thenCompose(ready -> bridge.serverReady()));
    }

    private BridgePlayer player(org.bukkit.entity.Player player) {
        return bridge.player(player.getName(), player.getUniqueId());
    }

    private void captureSnapshot(SnapshotSink sink) {
        Bukkit.getScheduler().runTask(this, () -> {
            if (sink.isCancelled()) return;
            if (!authority) { sink.fail(); return; }
            try {
                List<Player> players = new ArrayList<Player>();
                for (org.bukkit.entity.Player online : Bukkit.getOnlinePlayers()) players.add(player(online).identity());
                sink.submit(players); // Same main-thread order as joined/left below.
            } catch (RuntimeException failure) { sink.fail(); }
        });
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void login(AsyncPlayerPreLoginEvent event) {
        if (!loginGate || event.getLoginResult() != AsyncPlayerPreLoginEvent.Result.ALLOWED) return;
        if (!event.isAsynchronous()) {
            event.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, "无法在游戏线程等待 Core");
            return;
        }
        try {
            // This is an asynchronous login worker, never the game thread.
            // The default request budget is 3 seconds; bound the outer wait as well.
            LoginDecision decision = bridge.player(event.getName(), event.getUniqueId()).login().get(4, TimeUnit.SECONDS);
            if (!decision.allowed()) {
                String message = decision.reason();
                if (!decision.code().isEmpty()) message += "\n绑定验证码：" + decision.code();
                event.disallow(AsyncPlayerPreLoginEvent.Result.KICK_WHITELIST, message);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            event.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, "Core 暂不可用，请稍后重试");
        } catch (Exception unavailable) {
            event.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, "Core 暂不可用，请稍后重试");
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void joined(PlayerJoinEvent event) { if (authority) observe(player(event.getPlayer()).joined()); }

    @EventHandler(priority = EventPriority.MONITOR)
    public void left(PlayerQuitEvent event) { if (authority) observe(player(event.getPlayer()).left()); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void chat(AsyncPlayerChatEvent event) {
        observe(player(event.getPlayer()).chat(event.getMessage()));
    }

    private PasswordOperationResult applyAuthMePassword(
            Plugin authPlugin, Player identity, String password, boolean requireForceChange, boolean isReset) {
        // Reference flow matching EasyBot's AuthMeUtils integration (implement in ShitBotUltra-Minecraft):
        //   AuthMeApi api = AuthMeApi.getInstance();
        //   if (!api.isRegistered(identity.name())) {
        //       throw new ActionRejectedException("NOT_FOUND", "Player is not registered in AuthMe");
        //   }
        //   api.changePassword(identity.name(), password); // never log password or send via console command
        //   boolean forceLogoutApplied = false;
        //   if (requireForceChange) {
        //       org.bukkit.entity.Player online = findPlayer(identity);
        //       if (online != null && online.isOnline()) {
        //           api.forceLogout(online);
        //           forceLogoutApplied = true;
        //       }
        //   }
        //   return PasswordOperationResult.accepted(identity, authPlugin.getName(), forceLogoutApplied,
        //           isReset ? "Temporary password applied" : "Password changed");
        // AuthMe v3 API does not store a persistent force-change flag for offline players, so
        // forceChangeApplied should stay false when forceLogout did not run.
        return PasswordOperationResult.rejected(identity, authPlugin.getName(), "AuthMe API not wired in example host");
    }

    private org.bukkit.entity.Player findPlayer(Player identity) {
        if (identity.identityMode() == IdentityMode.OFFLINE) return Bukkit.getPlayerExact(identity.name());
        org.bukkit.entity.Player player = Bukkit.getPlayer(UUID.fromString(identity.uuid()));
        return player != null && player.getName().equals(identity.name()) ? player : null;
    }

    private <T> CompletionStage<T> gameTask(CancellationToken cancellation, Supplier<T> work) {
        CompletableFuture<T> result = new CompletableFuture<T>();
        try {
            Bukkit.getScheduler().runTask(this, () -> {
                if (cancellation.isCancelled() || !isEnabled()) {
                    result.completeExceptionally(new ActionRejectedException("CANCELED"));
                    return;
                }
                try { result.complete(work.get()); }
                catch (Throwable failure) { result.completeExceptionally(failure); }
            });
        } catch (RuntimeException notScheduled) {
            result.completeExceptionally(new ActionRejectedException("CANCELED"));
        }
        return result;
    }

    private void observe(CompletionStage<?> result) {
        result.whenComplete((value, failure) -> {
            if (failure != null) getLogger().warning("Core 操作未确认，请检查连接状态");
        });
    }

    @Override public void onDisable() { if (bridge != null) bridge.close(); }
}
