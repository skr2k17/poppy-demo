package com.museatlas.poppy.a2a.peer;

import com.museatlas.poppy.observability.PoppyLog;
import com.museatlas.poppy.observability.PoppyPhase;
import com.museatlas.poppy.observability.TraceContext;
import com.museatlas.poppy.protocol.a2a.TaskState;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** Orion Concierge's internal task executor (simulated restaurant-booking backend, fictional data). */
@Component
public class OrionTaskEngine {

    private static final Logger log = LoggerFactory.getLogger(OrionTaskEngine.class);

    private final Map<String, Task> tasks = new ConcurrentHashMap<>();
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(
            r -> Thread.ofPlatform().name("orion-worker").daemon(true).unstarted(r));

    public static final class Task {
        final String id;
        final String skill;
        final Map<String, Object> input;
        final String subject;
        final String actor;
        volatile TaskState state = TaskState.SUBMITTED;
        volatile Map<String, Object> artifact;

        Task(String id, String skill, Map<String, Object> input, String subject, String actor) {
            this.id = id;
            this.skill = skill;
            this.input = input;
            this.subject = subject;
            this.actor = actor;
        }

        public String id() { return id; }
        public TaskState state() { return state; }
        public Map<String, Object> artifact() { return artifact; }
    }

    public Task submit(String skill, Map<String, Object> input, String subject, String actor) {
        Task task = new Task("task-" + UUID.randomUUID().toString().substring(0, 8), skill, input, subject, actor);
        tasks.put(task.id, task);
        PoppyLog.of(log, PoppyPhase.A2A_TASK_DELEGATE).kv("taskId", task.id).kv("skill", skill)
                .kv("subject", subject).kv("actor", actor)
                .info("Task {} SUBMITTED - skill '{}' for {} delegated by {}", task.id, skill, subject, actor);
        worker.execute(TraceContext.propagating(() -> {
            try (var ignored = TraceContext.route("orion-concierge", "orion-booking-backend", PoppyPhase.A2A_TASK_STATUS)) {
                transition(task, TaskState.WORKING, "searching restaurants near " + input.get("district"));
            }
        }));
        worker.schedule(TraceContext.propagating(() -> {
            try (var ignored = TraceContext.route("orion-concierge", "orion-booking-backend", PoppyPhase.A2A_TASK_STATUS)) {
                complete(task);
            }
        }), 600, TimeUnit.MILLISECONDS);
        return task;
    }

    public Task find(String id) {
        return tasks.get(id);
    }

    private void complete(Task task) {
        String district = String.valueOf(task.input.getOrDefault("district", "Baixa"));
        boolean alfama = "Alfama".equalsIgnoreCase(district);
        Map<String, Object> artifact = new LinkedHashMap<>();
        artifact.put("type", "dining.reservation");
        artifact.put("restaurant", alfama ? "Taberna da Luz" : "Cais do Sal");
        artifact.put("address", alfama ? "Beco das Lanternas 4, Alfama, Lisbon" : "Rua do Cais 19, Belém, Lisbon");
        artifact.put("walkFromMuseum", alfama ? "6 min" : "9 min");
        artifact.put("date", task.input.get("date"));
        artifact.put("time", task.input.getOrDefault("time", "19:30"));
        artifact.put("partySize", task.input.get("partySize"));
        artifact.put("guestName", task.input.get("guestName"));
        artifact.put("notes", "Vegetarian-friendly tasting menu requested; traditional ambience");
        artifact.put("confirmation", "ORN-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase());
        artifact.put("cancellationPolicy", "Free cancellation until 24h before");
        task.artifact = artifact;
        PoppyLog.of(log, PoppyPhase.A2A_TASK_STATUS).kv("taskId", task.id).kv("restaurant", artifact.get("restaurant"))
                .info("Booking backend confirmed {} at {} {} for {} guests", artifact.get("restaurant"),
                        artifact.get("date"), artifact.get("time"), artifact.get("partySize"));
        transition(task, TaskState.COMPLETED, "reservation " + artifact.get("confirmation") + " confirmed");
    }

    private void transition(Task task, TaskState next, String reason) {
        TaskState previous = task.state;
        task.state = next;
        PoppyLog.of(log, PoppyPhase.A2A_TASK_STATUS).kv("taskId", task.id).kv("from", previous).kv("to", next)
                .info("Task {} {} → {} : {}", task.id, previous, next, reason);
    }

    @PreDestroy
    void shutdown() {
        worker.shutdownNow();
    }
}
