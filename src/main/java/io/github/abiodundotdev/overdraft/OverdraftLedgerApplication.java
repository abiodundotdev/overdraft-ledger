package io.github.abiodundotdev.overdraft;

import java.time.Clock;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@EnableJpaRepositories(considerNestedRepositories = true)
public class OverdraftLedgerApplication {
    public static void main(String[] args) {
        SpringApplication.run(OverdraftLedgerApplication.class, args);
    }

    @Bean
    Clock clock() { return Clock.systemUTC(); }
}
