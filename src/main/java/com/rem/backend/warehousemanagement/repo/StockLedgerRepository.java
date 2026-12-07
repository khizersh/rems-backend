package com.rem.backend.warehousemanagement.repo;

import com.rem.backend.warehousemanagement.entity.StockLedger;
import com.rem.backend.enums.StockRefType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface StockLedgerRepository extends JpaRepository<StockLedger, Long> {

    Page<StockLedger> findByWarehouseIdOrderByTxnDateDesc(Long warehouseId, Pageable pageable);

    Page<StockLedger> findByItemIdOrderByTxnDateDesc(Long itemId, Pageable pageable);

    Page<StockLedger> findByWarehouseIdAndItemIdOrderByTxnDateDesc(Long warehouseId, Long itemId, Pageable pageable);

    List<StockLedger> findByRefTypeAndRefId(StockRefType refType, Long refId);

    @Query(value = """
        SELECT sl.id
        FROM stock_ledger sl
        WHERE sl.warehouse_id = :warehouseId
          AND sl.item_id = :itemId
          AND sl.ref_type IN (:movementTypes)
          AND sl.qty_out > 0
          AND sl.id > COALESCE((
              SELECT MIN(confirmation.id)
              FROM stock_ledger confirmation
              WHERE confirmation.warehouse_id = :warehouseId
                AND confirmation.item_id = :itemId
                AND confirmation.ref_type = 'VENDOR_INVOICE_CONFIRMATION'
                AND confirmation.ref_id = :invoiceId
          ), 0)
        ORDER BY sl.id
        LIMIT 1
        FOR UPDATE
        """, nativeQuery = true)
    Optional<Long> findDownstreamMovementForUpdate(
            @Param("warehouseId") Long warehouseId,
            @Param("itemId") Long itemId,
            @Param("invoiceId") Long invoiceId,
            @Param("movementTypes") List<String> movementTypes);

    Page<StockLedger> findByRefTypeAndRefId(StockRefType refType, Long refId, Pageable pageable);

    @Query("SELECT sl FROM StockLedger sl WHERE sl.warehouseId = :warehouseId AND sl.txnDate BETWEEN :startDate AND :endDate ORDER BY sl.txnDate DESC")
    Page<StockLedger> findByWarehouseAndDateRange(@Param("warehouseId") Long warehouseId,
                                                  @Param("startDate") LocalDateTime startDate,
                                                  @Param("endDate") LocalDateTime endDate,
                                                  Pageable pageable);

    @Query("SELECT sl FROM StockLedger sl WHERE sl.itemId = :itemId AND sl.txnDate BETWEEN :startDate AND :endDate ORDER BY sl.txnDate DESC")
    Page<StockLedger> findByItemAndDateRange(@Param("itemId") Long itemId,
                                           @Param("startDate") LocalDateTime startDate,
                                           @Param("endDate") LocalDateTime endDate,
                                           Pageable pageable);

    @Query("SELECT sl FROM StockLedger sl WHERE sl.refType = :refType ORDER BY sl.txnDate DESC")
    Page<StockLedger> findByRefType(@Param("refType") StockRefType refType, Pageable pageable);
}
