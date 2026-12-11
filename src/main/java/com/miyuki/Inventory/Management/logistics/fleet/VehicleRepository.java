package com.miyuki.Inventory.Management.logistics.fleet;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface VehicleRepository extends JpaRepository<Vehicle, Long> {
    boolean existsByPlate(String plate);

    boolean existsByPlateAndIdNot(String plate, Long id);

    boolean existsByDriverIdAndIdNot(Long driverId, Long id);

    boolean existsByDriverId(Long driverId);

    Page<Vehicle> findByStatus(VehicleStatus status, Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT v FROM Vehicle v WHERE v.id = :vehicleId")
    Optional<Vehicle> findByIdForUpdate(@Param("vehicleId") Long vehicleId);
}
