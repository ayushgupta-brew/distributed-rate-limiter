package com.ayush.ratelimiterservice.Config;


import com.ayush.ratelimiterservice.Interceptor.RateLimitInterceptor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Without this class Spring never calls the interceptor. */
@Configuration
public class WebConfig implements WebMvcConfigurer {

    private final RateLimitInterceptor rateLimitInterceptor;

    public WebConfig(RateLimitInterceptor rateLimitInterceptor) {
        this.rateLimitInterceptor = rateLimitInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        // Only the public API is limited. /admin, /metrics and /actuator are not,
        // so the dashboard and Prometheus keep working even when a client is blocked.
        registry.addInterceptor(rateLimitInterceptor).addPathPatterns("/api/**");
    }
}