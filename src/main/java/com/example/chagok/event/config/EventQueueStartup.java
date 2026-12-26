package com.example.chagok.event.config;

import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import com.example.chagok.event.repository.EventRepository;
import com.example.chagok.event.service.EventWorker;

/** Reconcile interrupted jobs before serving traffic. An unavailable queue fails startup. */
@Component
public class EventQueueStartup implements SmartInitializingSingleton {
    private final EventRepository repository;
    private final EventWorker worker;
    public EventQueueStartup(EventRepository repository,EventWorker worker) {
        this.repository=repository; this.worker=worker;
    }
    @Override public void afterSingletonsInstantiated() { repository.recoverReservations(); }
    @EventListener(ApplicationReadyEvent.class)
    public void startWorker() { worker.signal(); }
}
