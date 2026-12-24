package com.rem.backend.payrollmanagement.repository;

import com.rem.backend.payrollmanagement.entity.SalarySlip;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface SalarySlipRepository extends JpaRepository<SalarySlip, Long> {
    List<SalarySlip> findByEmployeeId(Long employeeId);
    Page<SalarySlip> findByEmployeeId(Long employeeId, Pageable pageable);
    List<SalarySlip> findByOrganizationIdAndSalaryMonthAndSalaryYear(Long organizationId, Integer month, Integer year);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM SalarySlip s WHERE s.organizationId = :organizationId " +
            "AND s.salaryMonth = :month AND s.salaryYear = :year ORDER BY s.id")
    List<SalarySlip> findByOrganizationIdAndSalaryMonthAndSalaryYearForUpdate(
            @Param("organizationId") Long organizationId,
            @Param("month") Integer month,
            @Param("year") Integer year);
    Optional<SalarySlip> findByEmployeeIdAndSalaryMonthAndSalaryYear(Long employeeId, Integer month, Integer year);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM SalarySlip s WHERE s.id = :id")
    Optional<SalarySlip> findByIdForUpdate(@Param("id") Long id);
    Page<SalarySlip> findByOrganizationId(Long organizationId, Pageable pageable);
    long countByOrganizationIdAndSalaryMonthAndSalaryYear(Long organizationId, Integer month, Integer year);
}
