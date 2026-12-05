package com.rem.backend.repository;

import com.rem.backend.entity.vendor.VendorAccount;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.data.domain.Pageable;

@Repository
public interface VendorAccountRepo extends JpaRepository<VendorAccount , Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT v FROM VendorAccount v WHERE v.id = :id")
    Optional<VendorAccount> findByIdForUpdate(@Param("id") Long id);

    List<VendorAccount> findByNameContainingIgnoreCase(String name);
    Page<VendorAccount> findAllByOrganizationId(long organizationId, Pageable pageable);

    @Query("""
    SELECT v
    FROM VendorAccount v
    WHERE v.organizationId = :organizationId
      AND (
           :vendorName IS NULL
           OR :vendorName = ''
           OR LOWER(v.name) LIKE LOWER(CONCAT('%', :vendorName, '%'))
      )
""")
    Page<VendorAccount> findByOrganizationIdWithSearch(
            @Param("organizationId") long organizationId,
            @Param("vendorName") String vendorName,
            Pageable pageable
    );

    @Query(value =  " SELECT id , name FROM vendor_account  WHERE organization_id = :organizationId ;" , nativeQuery = true)
    List<Map<String , Object>> findAllByOrgId(long organizationId);


    @Query(value =  " SELECT COALESCE(sum(va.total_credit_amount), 0) FROM vendor_account va WHERE organization_id = :organizationId ;" , nativeQuery = true)
    double findTotalPayableByOrgId(long organizationId);
}
