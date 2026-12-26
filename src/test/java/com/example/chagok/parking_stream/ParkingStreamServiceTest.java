package com.example.chagok.parking_stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.example.chagok.branch.repository.BranchRepository;
import com.example.chagok.config.jwt.LoginUser;

class ParkingStreamServiceTest {
    private static LoginUser member(long id) { return new LoginUser(id, LoginUser.ROLE_MEMBER); }

    static class Emitter extends SseEmitter {
        int sends;
        boolean broken;
        final List<String> events = new ArrayList<>();
        @Override public void send(SseEventBuilder builder) throws IOException {
            if (broken) throw new IOException("disconnected");
            sends++;
            builder.build().forEach(part -> events.add(part.getData().toString()));
        }
    }

    static class Streams extends ParkingStreamService {
        final List<Emitter> emitters = new ArrayList<>();
        Streams(BranchRepository branches, TaskExecutor executor) { super(branches, executor, 30000); }
        @Override protected SseEmitter createEmitter() {
            var emitter = new Emitter();
            emitters.add(emitter);
            return emitter;
        }
    }

    private BranchRepository branches() {
        var branches = mock(BranchRepository.class);
        when(branches.existsById(1L)).thenReturn(true);
        when(branches.existsById(2L)).thenReturn(true);
        return branches;
    }

    @Test void sendsInitialSyncAndOnlyNotifiesTheSelectedBranch() {
        var streams = new Streams(branches(), Runnable::run);
        streams.subscribe(member(1), 1L);
        streams.subscribe(member(2), 2L);
        assertEquals(1, streams.emitters.get(0).sends);
        assertTrue(streams.emitters.get(0).events.stream().anyMatch(e -> e.contains("event:connect")));
        streams.changed(1);
        assertEquals(2, streams.emitters.get(0).sends);
        assertEquals(1, streams.emitters.get(1).sends);
        assertTrue(streams.emitters.get(0).events.stream().anyMatch(e -> e.contains("event:parking-changed")));
        streams.shutdown();
    }

    @Test void brokenConnectionIsRemovedAndDoesNotConsumeTheMemberLimit() {
        var streams = new Streams(branches(), Runnable::run);
        for (int i = 0; i < 3; i++) streams.subscribe(member(1), 1L);
        assertEquals(429, assertThrows(ResponseStatusException.class,
                () -> streams.subscribe(member(1), 2L)).getStatusCode().value());
        streams.emitters.get(0).broken = true;
        streams.changed(1);
        assertDoesNotThrow(() -> streams.subscribe(member(1), 2L));
        streams.shutdown();
    }

    @Test void rejectsUnauthenticatedAdminInvalidAndMissingBranchRequests() {
        var streams = new Streams(branches(), Runnable::run);
        assertEquals(401, assertThrows(ResponseStatusException.class,
                () -> streams.subscribe(null, 1L)).getStatusCode().value());
        assertEquals(403, assertThrows(ResponseStatusException.class,
                () -> streams.subscribe(new LoginUser(1L, LoginUser.ROLE_ADMIN), 1L)).getStatusCode().value());
        assertEquals(400, assertThrows(ResponseStatusException.class,
                () -> streams.subscribe(member(1), 0L)).getStatusCode().value());
        assertEquals(404, assertThrows(ResponseStatusException.class,
                () -> streams.subscribe(member(1), 99L)).getStatusCode().value());
    }

    @Test void coalescesChangesWhileAnAsyncSendIsPending() {
        var tasks = new ArrayList<Runnable>();
        var streams = new Streams(branches(), tasks::add);
        streams.subscribe(member(1), 1L);
        for (int i = 0; i < 100; i++) streams.changed(1);
        assertEquals(1, tasks.size());
        tasks.remove(0).run();
        assertEquals(2, streams.emitters.get(0).sends); // connect + one current-state signal
        assertTrue(tasks.isEmpty());
        streams.shutdown();
    }

    @Test void saturatedSenderDoesNotBlockOrFailTheDatabaseMutation() {
        var executor = mock(TaskExecutor.class);
        doThrow(new TaskRejectedException("busy")).when(executor).execute(any());
        var streams = new Streams(branches(), executor);
        for (int i = 0; i < 5; i++) assertDoesNotThrow(() -> streams.subscribe(member(1), 1L));
        assertDoesNotThrow(() -> streams.changed(1));
    }
}
