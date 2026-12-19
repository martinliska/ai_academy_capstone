package com.fabricassistant.ai;

import com.fabricassistant.config.FabricProperties;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/**
 * Wraps every external model call with a timeout, bounded retries with exponential backoff
 * and a per-operation circuit breaker (NFR-2).
 */
@Component
public class AiCallGuard {

    private static final Logger log = LoggerFactory.getLogger(AiCallGuard.class);

    private final ExecutorService executor;
    private final Duration timeout;
    private final RetryConfig retryConfig;
    private final CircuitBreakerRegistry breakers;
    private final ConcurrentHashMap<String, Retry> retries = new ConcurrentHashMap<>();

    public AiCallGuard(FabricProperties props, @Qualifier("aiCallExecutor") ExecutorService executor) {
        this.executor = executor;
        FabricProperties.Ai ai = props.ai();
        this.timeout = ai.timeout();
        this.retryConfig = RetryConfig.custom()
                .maxAttempts(Math.max(1, ai.maxAttempts()))
                .intervalFunction(IntervalFunction.ofExponentialRandomBackoff(ai.initialBackoff(), 2.0, 0.3))
                .ignoreExceptions(CallNotPermittedException.class, IllegalArgumentException.class)
                .build();
        this.breakers = CircuitBreakerRegistry.of(CircuitBreakerConfig.custom()
                .failureRateThreshold(ai.circuitBreaker().failureRateThreshold())
                .slidingWindowSize(ai.circuitBreaker().slidingWindowSize())
                .minimumNumberOfCalls(Math.min(5, ai.circuitBreaker().slidingWindowSize()))
                .waitDurationInOpenState(ai.circuitBreaker().openStateDuration())
                .build());
    }

    /**
     * Executes {@code call} under the named operation's breaker and retry policy.
     *
     * @throws AiCallException when all attempts fail, time out, or the breaker is open
     */
    public <T> T call(String operation, Supplier<T> call) {
        CircuitBreaker breaker = breakers.circuitBreaker(operation);
        Retry retry = retries.computeIfAbsent(operation, name -> Retry.of(name, retryConfig));
        Supplier<T> guarded = CircuitBreaker.decorateSupplier(breaker, () -> withTimeout(call));
        guarded = Retry.decorateSupplier(retry, guarded);
        try {
            return guarded.get();
        } catch (CallNotPermittedException e) {
            log.warn("AI call '{}' short-circuited: breaker is {}", operation, breaker.getState());
            throw new AiCallException(operation + ": circuit open", e);
        } catch (AiCallException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new AiCallException(operation + " failed: " + e.getMessage(), e);
        }
    }

    private <T> T withTimeout(Supplier<T> call) {
        Future<T> future = executor.submit(call::get);
        try {
            return future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            throw new AiCallException("timed out after " + timeout, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            throw new AiCallException("interrupted", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException re) throw re;
            throw new AiCallException(cause.getMessage(), cause);
        }
    }

    public static class AiCallException extends RuntimeException {
        public AiCallException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
