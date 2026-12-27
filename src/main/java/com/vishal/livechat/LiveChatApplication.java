package com.vishal.livechat;

import com.vishal.livechat.config.ProductionConfigCheck;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Entry point (Program.cs). @SpringBootApplication = @Configuration + @EnableAutoConfiguration
 * + @ComponentScan: it scans this package and everything below it for @Component, @Service,
 * @Controller ... classes and registers them in the DI container.
 */
@EnableScheduling   // lets @Scheduled methods run (like a hosted BackgroundService)
@SpringBootApplication
public class LiveChatApplication {

    public static void main(String[] args) {
        try {
            ProductionConfigCheck.verify(System.getenv());   // clear message instead of a deep stack trace
        } catch (IllegalStateException e) {
            System.err.println();
            System.err.println("STARTUP ERROR: " + e.getMessage());
            System.err.println();
            System.exit(1);
        }
        SpringApplication.run(LiveChatApplication.class, args);
    }
}
