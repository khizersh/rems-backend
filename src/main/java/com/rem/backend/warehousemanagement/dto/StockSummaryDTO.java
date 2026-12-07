package com.rem.backend.warehousemanagement.dto;

import lombok.Data;

import java.math.BigDecimal;

@Data
public class StockSummaryDTO {

    private Long warehouseId;
    private String warehouseName;
    private Long itemId;
    private String itemName;
    private BigDecimal quantity;
    private BigDecimal physicalQuantity;
    private BigDecimal invoicedQuantity;
    private BigDecimal adjustedQuantity;
    private BigDecimal uninvoicedQuantity;
    private BigDecimal issuableQuantity;
    private BigDecimal reservedQuantity;
    private BigDecimal availableQuantity;
    private BigDecimal avgRate;
    private BigDecimal averageRate;
    private BigDecimal totalValue;
    // Legacy aliases represent the entire valued pool, not invoice-only balances.
    @Deprecated
    private BigDecimal invoiceConfirmedAverageRate;
    @Deprecated
    private BigDecimal invoiceConfirmedStockValue;
    private BigDecimal confirmedOrExpenseQuantity;
    private BigDecimal confirmedOrExpenseAllocatedValue;
    private BigDecimal adjustedStockValue;
    private BigDecimal valuedStockValue;
    private String physicalStockStatus;
}
