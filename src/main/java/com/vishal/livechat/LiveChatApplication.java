package com.vishal.livechat;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Entry point (Program.cs). @SpringBootApplication = @Configuration + @EnableAutoConfiguration
 * + @ComponentScan: it scans this package and everything below it for @Component, @Service,
 * @Controller ... classes and registers them in the DI container.
 */
@SpringBootApplication
public class LiveChatApplication {

    public static void main(String[] args) {
        SpringApplication.run(LiveChatApplication.class, args);
    }
}
