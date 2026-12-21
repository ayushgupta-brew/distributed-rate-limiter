package com.ayush.ratelimiterservice.Exception;

/** Thrown when Redis is unreachable and ratelimit.fail-open is false. Becomes HTTP 503. */
public class RateLimiterUnavailableException extends RuntimeException {

    public RateLimiterUnavailableException(Throwable cause) {
        super("Rate limiter is unavailable", cause);
    }
}