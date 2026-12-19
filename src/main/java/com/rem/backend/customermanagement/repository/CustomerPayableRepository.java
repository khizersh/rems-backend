package com.rem.backend.customermanagement.repository;

import com.rem.backend.customermanagement.entity.CustomerPayable;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface CustomerPayableRepository extends JpaRepository<CustomerPayable, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select cp from CustomerPayable cp where cp.id = :id")
    Optional<CustomerPayable> findByIdForUpdate(@Param("id") long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select cp from CustomerPayable cp join cp.feeDetails fee where fee.id = :feeId")
    Optional<CustomerPayable> findByFeeDetailIdForUpdate(@Param("feeId") long feeId);

    @Query("""
            SELECT cp
            FROM CustomerPayable cp
            JOIN FETCH cp.details d
            WHERE cp.booking.id = :bookingId
            AND cp.unit.id = :unitId
            """)
    Optional<CustomerPayable> findWithDetails(long bookingId, long unitId);

    Optional<CustomerPayable> findByBooking_IdAndUnit_Id(Long bookingId, Long unitId);


}
