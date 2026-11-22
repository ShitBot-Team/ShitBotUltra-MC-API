package shitbotteam.ultra.minecraft.api;

import java.util.concurrent.CompletionStage;

/**
 * Typed platform callback. Schedule work on the proper game thread and check
 * cancellation there before any effect. Return promptly without waiting.
 */
@FunctionalInterface
public interface GameAction<T, R> {
    CompletionStage<R> handle(T value, CancellationToken cancellation);
}
