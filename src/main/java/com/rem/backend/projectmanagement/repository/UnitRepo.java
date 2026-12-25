package com.rem.backend.projectmanagement.repository;

import com.rem.backend.projectmanagement.entity.Floor;
import com.rem.backend.projectmanagement.entity.Unit;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;
import java.util.Optional;

@Repository
public interface UnitRepo extends JpaRepository<Unit, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from Unit u where u.id = :unitId")
    Optional<Unit> findByIdForUpdate(@Param("unitId") long unitId);

    Page<Unit> findByFloorId(long floorId, Pageable pageable);
    List<Unit> findByFloorId(long floorId);
    List<Unit> findByFloorIdIn(List<Long> floorIds);

    int countByFloorId(Long floorId);

    @Query("""
    SELECT u.id AS id,
           u.serialNo AS serialNo,
           u.isBooked AS booked,
           f.floor AS floorNo,
           p.name AS projectName
    FROM Unit u
    JOIN Floor f ON u.floorId = f.id
    JOIN Project p ON f.projectId = p.id
    WHERE u.id = :unitId
""")
    Map<String , Object> findUnitDetails(@Param("unitId") long unitId);

    @Query(value = "SELECT u.serial_no FROM unit u WHERE u.id = :id" , nativeQuery = true)
    String findUnitSerialById(long id);

    @Query(value = "SELECT id as id, serial_no as serialNo  FROM unit  WHERE floor_id = :floorId And is_booked = 0 ;", nativeQuery = true)
    List<Map<String , Object>> findAllUnitByFloorIdAndIsBookedFalse(long floorId);




}
