package com.example.chagok.parking_stream;

import static org.mockito.Mockito.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionSynchronizationUtils;

class ParkingChangeNotifierTest {
    private final ParkingStreamService streams = mock(ParkingStreamService.class);
    private final ParkingChangeNotifier notifier = new ParkingChangeNotifier(streams);

    @AfterEach void clear() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test void sendsOncePerBranchOnlyAfterCommit() {
        TransactionSynchronizationManager.initSynchronization();
        notifier.changed(1L);
        notifier.changed(1L);
        notifier.changed(2L);
        verifyNoInteractions(streams);
        TransactionSynchronizationUtils.triggerAfterCommit();
        verify(streams).changed(1);
        verify(streams).changed(2);
        verifyNoMoreInteractions(streams);
    }

    @Test void rollbackDoesNotSend() {
        TransactionSynchronizationManager.initSynchronization();
        notifier.changed(1L);
        TransactionSynchronizationUtils.triggerAfterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
        verifyNoInteractions(streams);
    }

    @Test void alreadyCommittedOperationCanSignalWithoutHoldingATransaction() {
        notifier.changed(1L);
        verify(streams).changed(1);
    }
}
