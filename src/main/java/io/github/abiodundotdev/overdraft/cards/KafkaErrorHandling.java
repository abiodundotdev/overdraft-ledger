package io.github.abiodundotdev.overdraft.cards;

import com.fasterxml.jackson.core.JsonProcessingException;
import io.github.abiodundotdev.overdraft.line.LineService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.ExponentialBackOff;

/** Transient failures retry with exponential back-off; poison messages and unknown lines go to "<topic>.DLT". */
@Configuration
public class KafkaErrorHandling {
    @Bean
    DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> template) {
        var backOff = new ExponentialBackOff(200, 2.0);
        backOff.setMaxElapsedTime(15_000);
        var handler = new DefaultErrorHandler(new DeadLetterPublishingRecoverer(template), backOff);
        handler.addNotRetryableExceptions(JsonProcessingException.class, AuthorisationsConsumer.InvalidCardEventException.class,
                LineService.LineNotFoundException.class);
        return handler;
    }
}
