package com.ayush.ratelimiterservice;

import com.ayush.ratelimiterservice.Config.RateLimitProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties(RateLimitProperties.class)
public class RateLimiterServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(RateLimiterServiceApplication.class, args);
    }

}
