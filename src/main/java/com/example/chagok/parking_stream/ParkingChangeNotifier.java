package com.example.chagok.parking_stream;

import java.util.LinkedHashSet;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class ParkingChangeNotifier {
    private final ParkingStreamService streams;

    public ParkingChangeNotifier(ParkingStreamService streams) {
        this.streams = streams;
    }

    // 같은 트랜잭션에서 여러 면을 바꿔도 지점별로 커밋 후 한 번만 신호를 보냅니다.
    public void changed(Long branchId) {
        if (branchId == null) return;
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            streams.changed(branchId);
            return;
        }
        for (var synchronization : TransactionSynchronizationManager.getSynchronizations()) {
            if (synchronization instanceof Pending pending && pending.owner == this) {
                pending.branches.add(branchId);
                return;
            }
        }
        var pending = new Pending(this);
        pending.branches.add(branchId);
        TransactionSynchronizationManager.registerSynchronization(pending);
    }

    private static final class Pending implements TransactionSynchronization {
        final ParkingChangeNotifier owner;
        final Set<Long> branches = new LinkedHashSet<>();

        Pending(ParkingChangeNotifier owner) { this.owner = owner; }

        @Override
        public void afterCommit() { branches.forEach(owner.streams::changed); }
    }
}
