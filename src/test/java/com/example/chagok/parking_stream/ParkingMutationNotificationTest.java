package com.example.chagok.parking_stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.util.Optional;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionSynchronizationUtils;
import org.springframework.web.server.ResponseStatusException;
import com.example.chagok.auth.service.AccessChecker;
import com.example.chagok.branch.model.entity.BranchEntity;
import com.example.chagok.branch.repository.BranchRepository;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.parking_floor.model.dto.FloorDto;
import com.example.chagok.parking_floor.model.entity.FloorEntity;
import com.example.chagok.parking_floor.repository.FloorRepository;
import com.example.chagok.parking_floor.service.FloorService;
import com.example.chagok.parking_seat.model.entity.SeatEntity;
import com.example.chagok.parking_seat.model.entity.SeatType;
import com.example.chagok.parking_seat.repository.SeatRepository;
import com.example.chagok.parking_seat.service.SeatService;
import com.example.chagok.parking_zone.model.entity.ZoneEntity;
import com.example.chagok.parking_zone.repository.ZoneRepository;
import com.example.chagok.parking_zone.service.ZoneService;

class ParkingMutationNotificationTest {
    private final ParkingStreamService streams = mock(ParkingStreamService.class);
    private final ParkingChangeNotifier notifier = new ParkingChangeNotifier(streams);
    private final BranchRepository branches = mock(BranchRepository.class);
    private final FloorRepository floors = mock(FloorRepository.class);
    private final ZoneRepository zones = mock(ZoneRepository.class);
    private final SeatRepository seats = mock(SeatRepository.class);
    private final EntityManager entities = mock(EntityManager.class);
    private final AccessChecker access = mock(AccessChecker.class);
    private final LoginUser admin = new LoginUser(1L, LoginUser.ROLE_ADMIN);

    @AfterEach void clear() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test void floorZoneAndSeatCreateUpdateAndActivationAllInvalidateTheBranchAfterCommit() {
        var branch = mock(BranchEntity.class);
        when(branch.getBranchId()).thenReturn(1L);
        var floor = mock(FloorEntity.class);
        when(floor.getFloorId()).thenReturn(11L);
        when(floor.getFloorName()).thenReturn("B1");
        when(floor.getBranch()).thenReturn(branch);
        var zone = mock(ZoneEntity.class);
        when(zone.getZoneId()).thenReturn(21L);
        when(zone.getZoneName()).thenReturn("A");
        when(zone.getFloor()).thenReturn(floor);
        var seat = mock(SeatEntity.class);
        when(seat.getZone()).thenReturn(zone);
        when(seat.getSeatNo()).thenReturn("A-01");
        when(branches.findById(1L)).thenReturn(Optional.of(branch));
        when(floors.findById(11L)).thenReturn(Optional.of(floor));
        when(zones.findById(21L)).thenReturn(Optional.of(zone));
        when(seats.findById(31L)).thenReturn(Optional.of(seat));
        when(entities.find(FloorEntity.class, 11L)).thenReturn(floor);
        when(floors.save(any(FloorEntity.class))).thenAnswer(call -> call.getArgument(0));
        when(floors.saveAndFlush(any(FloorEntity.class))).thenAnswer(call -> call.getArgument(0));
        when(zones.saveAndFlush(any(ZoneEntity.class))).thenAnswer(call -> call.getArgument(0));
        when(seats.saveAndFlush(any(SeatEntity.class))).thenAnswer(call -> call.getArgument(0));
        var floorService = new FloorService(floors, branches, access, notifier);
        var zoneService = new ZoneService(zones, entities, access, notifier);
        var seatService = new SeatService(seats, floors, zones, entities, access, notifier);
        TransactionSynchronizationManager.initSynchronization();
        var dto = FloorDto.builder().branchId(1L).floorName("B2").floorOrder(-2).build();
        floorService.createFloor(admin, dto);
        floorService.updateFloor(admin, 11L, dto);
        floorService.changeActive(admin, 11L, false);
        zoneService.createZone(admin, 11L, "B", null);
        zoneService.updateZone(admin, 21L, "C", null);
        zoneService.changeActive(admin, 21L, false);
        seatService.createSeat(admin, 21L, "A-02", SeatType.NORMAL);
        seatService.updateSeat(admin, 31L, "A-03", SeatType.EV);
        seatService.changeActive(admin, 31L, false);
        verifyNoInteractions(streams);
        TransactionSynchronizationUtils.triggerAfterCommit();
        verify(streams).changed(1L);
        verifyNoMoreInteractions(streams);
    }

    @Test void failedSeatSaveDoesNotBroadcastAfterRollback() {
        var branch = mock(BranchEntity.class);
        when(branch.getBranchId()).thenReturn(1L);
        var floor = mock(FloorEntity.class);
        when(floor.getBranch()).thenReturn(branch);
        var zone = mock(ZoneEntity.class);
        when(zone.getFloor()).thenReturn(floor);
        when(zones.findById(21L)).thenReturn(Optional.of(zone));
        when(seats.saveAndFlush(any(SeatEntity.class))).thenThrow(new DataIntegrityViolationException("duplicate"));
        var service = new SeatService(seats, floors, zones, entities, access, notifier);
        TransactionSynchronizationManager.initSynchronization();
        assertThrows(ResponseStatusException.class, () -> service.createSeat(admin, 21L, "A-01", SeatType.NORMAL));
        TransactionSynchronizationUtils.triggerAfterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
        verifyNoInteractions(streams);
    }
}
