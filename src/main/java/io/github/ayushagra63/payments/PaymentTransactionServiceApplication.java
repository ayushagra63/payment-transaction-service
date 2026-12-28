package io.github.ayushagra63.payments;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

import java.time.Clock;

@SpringBootApplication
public class PaymentTransactionServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(PaymentTransactionServiceApplication.class, args);
    }

    /** Injected everywhere instead of calling Instant.now(), so tests can control time. */
    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }
}
