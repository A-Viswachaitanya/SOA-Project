package com.recurringflex.userservice;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.util.Arrays;
import java.util.stream.Stream;

// No in-memory user store: identity comes from JWTs checked at the gateway (avoids a generated default password)
@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
@EnableDiscoveryClient
@EnableScheduling
public class UserServiceApplication {

    public static void main(String[] args) {
        ConfigurableApplicationContext primary = SpringApplication.run(UserServiceApplication.class, args);

        // Second local instance for the load-balancing demo (app.extra-instance.port = 0 turns it off).
        // It has its own server port and Eureka registration, so the gateway balances across both.
        int extraPort = primary.getEnvironment().getProperty("app.extra-instance.port", Integer.class, 0);
        if (extraPort > 0) {
            String[] extraArgs = Stream.concat(
                    Arrays.stream(args).filter(a -> !a.startsWith("--server.port=")
                            && !a.startsWith("--app.extra-instance.port=")),
                    Stream.of(
                            "--server.port=" + extraPort,
                            "--app.extra-instance.port=0",              // don't start a third one
                            "--spring.jmx.enabled=false",               // Spring Tools enables JMX; avoid duplicate MBeans
                            "--spring.application.admin.enabled=false"))
                    .toArray(String[]::new);
            SpringApplication.run(UserServiceApplication.class, extraArgs);
        }
    }
}
