package io.github.ayushagra63.payments;

import org.springframework.boot.SpringApplication;

/**
 * Runs the service locally against throwaway containers: {@code ./mvnw spring-boot:test-run}.
 * No local PostgreSQL install needed.
 */
public class LocalDevApplication {

    public static void main(String[] args) {
        SpringApplication.from(PaymentTransactionServiceApplication::main)
                .with(TestcontainersConfiguration.class)
                .run(args);
    }
}
