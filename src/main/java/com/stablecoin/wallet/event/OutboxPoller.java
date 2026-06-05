package com.stablecoin.wallet.event;

import com.stablecoin.wallet.model.OutboxEvent;
import com.stablecoin.wallet.repository.OutboxRepository;
import jakarta.transaction.Transactional;
import lombok.RequiredArgsConstructor;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
@RequiredArgsConstructor
public class OutboxPoller {

    private final OutboxRepository outboxRepo;
    private final KafkaTemplate<String, Object> kafkaTemplate;

    @Scheduled(fixedRate = 5000)
    @Transactional
    public void pollAndPublish() {
        List<OutboxEvent> events = outboxRepo.findByProcessedFalse();
        for (OutboxEvent event : events) {
            kafkaTemplate.send("wallet-events", event.getAggregateId(), event.getPayload());
            event.setProcessed(true);
            outboxRepo.save(event);
        }
    }
}
