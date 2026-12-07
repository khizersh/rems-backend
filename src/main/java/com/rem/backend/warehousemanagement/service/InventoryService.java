package com.rem.backend.warehousemanagement.service;

import com.rem.backend.warehousemanagement.entity.Stock;
import com.rem.backend.warehousemanagement.entity.StockLedger;
import com.rem.backend.warehousemanagement.entity.Warehouse;
import com.rem.backend.enums.StockRefType;
import com.rem.backend.warehousemanagement.repo.StockRepository;
import com.rem.backend.warehousemanagement.repo.StockLedgerRepository;
import com.rem.backend.warehousemanagement.repo.WarehouseRepository;
import com.rem.backend.utility.ValidationService;
import jakarta.transaction.Transactional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class InventoryService {

    private final StockRepository stockRepository;
    private final StockLedgerRepository stockLedgerRepository;
    private final WarehouseRepository warehouseRepository;

    /**
     * Add stock to warehouse with rate calculation
     */
    @Transactional
    public BigDecimal addStock(Long warehouseId, Long itemId, BigDecimal quantity, BigDecimal rate,
                        StockRefType refType, Long refId, String remarks, String loggedInUser) {

        validateAddStockParams(warehouseId, itemId, quantity, rate, refType, refId, loggedInUser);

        // Validate warehouse exists and is active
        Warehouse warehouse = warehouseRepository.findById(warehouseId)
            .orElseThrow(() -> new IllegalArgumentException("Warehouse not found with ID: " + warehouseId));

        if (!warehouse.getActive()) {
            throw new IllegalArgumentException("Cannot add stock to inactive warehouse");
        }

        // Find existing stock or create new
        Stock stock = stockRepository.findForUpdate(warehouseId, itemId)
            .orElse(createNewStock(warehouseId, itemId, loggedInUser));

        BigDecimal addedValue = quantity.multiply(rate).setScale(4, RoundingMode.HALF_UP);
        BigDecimal newQuantity = stock.getQuantity().add(quantity);

        if (refType == StockRefType.DIRECT_EXPENSE_PURCHASE) {
            stock.setInvoicedQuantity(stock.getInvoicedQuantity().add(quantity));
            stock.setInvoicedValue(stock.getInvoicedValue().add(addedValue));
        } else if (refType == StockRefType.ADJUSTMENT) {
            stock.setAdjustedQuantity(stock.getAdjustedQuantity().add(quantity));
            stock.setAdjustedValue(stock.getAdjustedValue().add(addedValue));
        }
        updateAverageRate(stock);

        stock.setQuantity(newQuantity);
        stock.setUpdatedBy(loggedInUser);
        stock = stockRepository.save(stock);

        // Create stock ledger entry
        createStockLedgerEntry(warehouseId, itemId, refType, refId, quantity, BigDecimal.ZERO,
                              stock.getQuantity(), rate, addedValue, remarks, loggedInUser);

        log.info("Stock added: Warehouse={}, Item={}, Qty={}, Rate={}, NewBalance={}",
                warehouseId, itemId, quantity, rate, stock.getQuantity());
        return addedValue;
    }

    /**
     * Deduct stock from warehouse with negative stock prevention
     */
    @Transactional
    public BigDecimal deductStock(Long warehouseId, Long itemId, BigDecimal quantity,
                           StockRefType refType, Long refId, String remarks, String loggedInUser) {
        return deductStock(warehouseId, itemId, quantity, refType, refId, remarks, loggedInUser, null);
    }

    @Transactional
    public BigDecimal deductStock(Long warehouseId, Long itemId, BigDecimal quantity,
                           StockRefType refType, Long refId, String remarks, String loggedInUser,
                           Long projectId) {

        validateDeductStockParams(warehouseId, itemId, quantity, refType, refId, loggedInUser);

        // Find existing stock
        Stock stock = stockRepository.findForUpdate(warehouseId, itemId)
            .orElseThrow(() -> new IllegalArgumentException(
                "No stock available for item " + itemId + " in warehouse " + warehouseId));

        boolean valuedMovement = refType != StockRefType.GRN;
        BigDecimal availableQty = valuedMovement
                ? valuedQuantity(stock).subtract(stock.getReservedQuantity())
                : stock.getQuantity().subtract(valuedQuantity(stock));
        if (availableQty.compareTo(quantity) < 0) {
            throw new IllegalArgumentException(
                String.format("Insufficient %s stock. Available: %s, Requested: %s",
                        valuedMovement ? "available valued" : "uninvoiced", availableQty, quantity));
        }

        BigDecimal newQuantity = stock.getQuantity().subtract(quantity);
        BigDecimal movementAmount = BigDecimal.ZERO;
        BigDecimal movementRate = stock.getAvgRate();
        if (valuedMovement) {
            movementRate = stock.getAvgRate();
            movementAmount = getMovementValue(stock, quantity);
            removeValuedStock(stock, quantity, movementAmount);
        }
        stock.setQuantity(newQuantity);
        stock.setUpdatedBy(loggedInUser);
        stock = stockRepository.save(stock);

        createStockLedgerEntry(warehouseId, itemId, refType, refId, BigDecimal.ZERO, quantity,
                stock.getQuantity(), movementRate, movementAmount, remarks, loggedInUser, null, projectId);

        log.info("Stock deducted: Warehouse={}, Item={}, Qty={}, NewBalance={}",
                warehouseId, itemId, quantity, stock.getQuantity());
        return movementAmount;
    }

    /**
     * Transfer stock between warehouses
     */
    @Transactional
    public void transferStock(Long fromWarehouseId, Long toWarehouseId, Long itemId,
                             BigDecimal quantity, Long refId, String remarks, String loggedInUser) {

        validateDeductStockParams(fromWarehouseId, itemId, quantity, StockRefType.TRANSFER, refId, loggedInUser);
        ValidationService.validate(toWarehouseId, "Destination warehouse ID");
        if (fromWarehouseId.equals(toWarehouseId)) {
            throw new IllegalArgumentException("Source and destination warehouses cannot be the same");
        }

        Stock sourceStock;
        Stock destinationStock;
        if (fromWarehouseId < toWarehouseId) {
            sourceStock = stockRepository.findForUpdate(fromWarehouseId, itemId)
                    .orElseThrow(() -> new IllegalArgumentException("No stock found in source warehouse"));
            destinationStock = stockRepository.findForUpdate(toWarehouseId, itemId)
                    .orElseGet(() -> createNewStock(toWarehouseId, itemId, loggedInUser));
        } else {
            destinationStock = stockRepository.findForUpdate(toWarehouseId, itemId)
                    .orElseGet(() -> createNewStock(toWarehouseId, itemId, loggedInUser));
            sourceStock = stockRepository.findForUpdate(fromWarehouseId, itemId)
                    .orElseThrow(() -> new IllegalArgumentException("No stock found in source warehouse"));
        }

        BigDecimal availableQty = valuedQuantity(sourceStock).subtract(sourceStock.getReservedQuantity());
        if (availableQty.compareTo(quantity) < 0) {
            throw new IllegalArgumentException(String.format(
                    "Only valued stock can be transferred. Requested quantity: %s, available valued quantity: %s, uninvoiced physical quantity: %s.",
                    quantity, availableQty.max(BigDecimal.ZERO),
                    sourceStock.getQuantity().subtract(valuedQuantity(sourceStock)).max(BigDecimal.ZERO)));
        }

        BigDecimal transferRate = sourceStock.getAvgRate();
        BigDecimal transferValue = getMovementValue(sourceStock, quantity);
        BigDecimal adjustedTransferred = quantity.min(sourceStock.getAdjustedQuantity());
        BigDecimal invoicedTransferred = quantity.subtract(adjustedTransferred);

        sourceStock.setQuantity(sourceStock.getQuantity().subtract(quantity));
        removeValuedStock(sourceStock, quantity, transferValue);
        sourceStock.setUpdatedBy(loggedInUser);
        stockRepository.save(sourceStock);

        destinationStock.setQuantity(destinationStock.getQuantity().add(quantity));
        destinationStock.setInvoicedQuantity(destinationStock.getInvoicedQuantity().add(invoicedTransferred));
        destinationStock.setAdjustedQuantity(destinationStock.getAdjustedQuantity().add(adjustedTransferred));
        destinationStock.setInvoicedValue(destinationStock.getInvoicedValue().add(transferValue));
        destinationStock.setUpdatedBy(loggedInUser);
        updateAverageRate(destinationStock);
        stockRepository.save(destinationStock);

        createStockLedgerEntry(fromWarehouseId, itemId, StockRefType.TRANSFER, refId,
                BigDecimal.ZERO, quantity, sourceStock.getQuantity(), transferRate,
                transferValue, "Transfer OUT to warehouse " + toWarehouseId + " - " + remarks,
                loggedInUser, toWarehouseId, null);
        createStockLedgerEntry(toWarehouseId, itemId, StockRefType.TRANSFER, refId,
                quantity, BigDecimal.ZERO, destinationStock.getQuantity(), transferRate,
                transferValue, "Transfer IN from warehouse " + fromWarehouseId + " - " + remarks,
                loggedInUser, fromWarehouseId, null);

        log.info("Stock transferred: From={}, To={}, Item={}, Qty={}",
                fromWarehouseId, toWarehouseId, itemId, quantity);
    }

    /**
     * Adjust stock (positive or negative adjustment)
     */
    @Transactional
    public BigDecimal adjustStock(Long warehouseId, Long itemId, BigDecimal quantity,
                           Boolean increase, BigDecimal adjustmentRate, Long refId,
                           String remarks, String loggedInUser) {

        validateAdjustStockParams(warehouseId, itemId, quantity, increase, loggedInUser);

        BigDecimal movementValue;
        if (increase) {
            BigDecimal rate = adjustmentRate;
            if (rate == null || rate.signum() <= 0) {
                throw new IllegalArgumentException("Stock increase adjustment requires a positive valuation rate");
            }
            if (rate.stripTrailingZeros().scale() > 4
                    || quantity.multiply(rate).setScale(4, RoundingMode.HALF_UP).signum() == 0) {
                throw new IllegalArgumentException("Adjustment rate must have at most four decimals and produce a non-zero value");
            }

            movementValue = addStock(warehouseId, itemId, quantity, rate, StockRefType.ADJUSTMENT,
                    refId, "Stock increase adjustment: " + remarks, loggedInUser);
        } else {
            movementValue = deductStock(warehouseId, itemId, quantity, StockRefType.ADJUSTMENT,
                       refId, "Stock decrease adjustment: " + remarks, loggedInUser);
        }

        log.info("Stock adjusted: Warehouse={}, Item={}, Qty={}, Increase={}",
                warehouseId, itemId, quantity, increase);
        return movementValue;
    }

    /**
     * Reserve stock for future allocation
     */
    @Transactional
    public void reserveStock(Long warehouseId, Long itemId, BigDecimal quantity, String loggedInUser) {
        Stock stock = stockRepository.findForUpdate(warehouseId, itemId)
            .orElseThrow(() -> new IllegalArgumentException("Stock not found"));

        validatePositiveQuantity(quantity);
        BigDecimal availableQty = valuedQuantity(stock).subtract(stock.getReservedQuantity());
        if (availableQty.compareTo(quantity) < 0) {
            throw new IllegalArgumentException("Insufficient stock available for reservation");
        }

        stock.setReservedQuantity(stock.getReservedQuantity().add(quantity));
        stock.setUpdatedBy(loggedInUser);
        stockRepository.save(stock);

        createReservationLedgerEntry(stock, quantity, StockRefType.RESERVATION, loggedInUser);

        log.info("Stock reserved: Warehouse={}, Item={}, Qty={}", warehouseId, itemId, quantity);
    }

    /**
     * Release reserved stock
     */
    @Transactional
    public void releaseReservedStock(Long warehouseId, Long itemId, BigDecimal quantity, String loggedInUser) {
        validatePositiveQuantity(quantity);
        Stock stock = stockRepository.findForUpdate(warehouseId, itemId)
            .orElseThrow(() -> new IllegalArgumentException("Stock not found"));

        if (stock.getReservedQuantity().compareTo(quantity) < 0) {
            throw new IllegalArgumentException("Cannot release more than reserved quantity");
        }

        stock.setReservedQuantity(stock.getReservedQuantity().subtract(quantity));
        stock.setUpdatedBy(loggedInUser);
        stockRepository.save(stock);

        createReservationLedgerEntry(stock, quantity.negate(), StockRefType.RESERVATION_RELEASE, loggedInUser);

        log.info("Reserved stock released: Warehouse={}, Item={}, Qty={}", warehouseId, itemId, quantity);
    }

    // ====================== PRIVATE HELPER METHODS ======================

    private Stock createNewStock(Long warehouseId, Long itemId, String loggedInUser) {
        Stock stock = new Stock();
        stock.setWarehouseId(warehouseId);
        stock.setItemId(itemId);
        stock.setQuantity(BigDecimal.ZERO);
        stock.setReservedQuantity(BigDecimal.ZERO);
        stock.setAvgRate(BigDecimal.ZERO);
        stock.setInvoicedQuantity(BigDecimal.ZERO);
        stock.setInvoicedValue(BigDecimal.ZERO);
        stock.setAdjustedQuantity(BigDecimal.ZERO);
        stock.setAdjustedValue(BigDecimal.ZERO);
        stock.setCreatedBy(loggedInUser);
        stock.setUpdatedBy(loggedInUser);
        return stock;
    }

    @Transactional
    public void confirmInvoicedStock(Long warehouseId, Long itemId, BigDecimal quantity, BigDecimal rate,
                                     Long invoiceId, String loggedInUser) {
        if (quantity == null || quantity.signum() <= 0 || rate == null || rate.signum() < 0) {
            throw new IllegalArgumentException("Invoice-confirmed quantity and rate must be valid");
        }
        Stock stock = stockRepository.findForUpdate(warehouseId, itemId)
                .orElseThrow(() -> new IllegalArgumentException("GRN warehouse stock not found"));
        validatePositiveQuantity(quantity);
        BigDecimal uninvoicedQuantity = stock.getQuantity().subtract(valuedQuantity(stock));
        if (quantity.compareTo(uninvoicedQuantity) > 0) {
            throw new IllegalArgumentException("Invoice quantity exceeds uninvoiced warehouse stock");
        }
        BigDecimal invoiceValue = quantity.multiply(rate).setScale(4, RoundingMode.HALF_UP);
        stock.setInvoicedQuantity(stock.getInvoicedQuantity().add(quantity));
        stock.setInvoicedValue(stock.getInvoicedValue().add(invoiceValue));
        stock.setUpdatedBy(loggedInUser);
        updateAverageRate(stock);
        stockRepository.save(stock);
        createStockLedgerEntry(warehouseId, itemId, StockRefType.VENDOR_INVOICE_CONFIRMATION,
                invoiceId, BigDecimal.ZERO, BigDecimal.ZERO, stock.getQuantity(), rate, invoiceValue,
                "Vendor invoice confirmed stock value", loggedInUser);
    }

    @Transactional
    public void reverseInvoicedStock(Long warehouseId, Long itemId, BigDecimal quantity, BigDecimal rate,
                                     Long invoiceId, String loggedInUser) {
        validatePositiveQuantity(quantity);
        if (rate == null || rate.signum() < 0) {
            throw new IllegalArgumentException("Invoice rate must be non-negative");
        }
        Stock stock = stockRepository.findForUpdate(warehouseId, itemId)
                .orElseThrow(() -> new IllegalArgumentException("GRN warehouse stock not found"));
        BigDecimal value = quantity.multiply(rate).setScale(4, RoundingMode.HALF_UP);
        BigDecimal remainingQuantity = valuedQuantity(stock).subtract(quantity);
        BigDecimal remainingValue = valuedValue(stock).subtract(value);
        if (stock.getInvoicedQuantity().compareTo(quantity) < 0
                || remainingQuantity.compareTo(stock.getReservedQuantity()) < 0
                || remainingValue.signum() < 0
                || (remainingQuantity.signum() == 0 && remainingValue.signum() != 0)) {
            throw new IllegalArgumentException("Vendor invoice stock value can no longer be reversed");
        }
        stock.setInvoicedQuantity(stock.getInvoicedQuantity().subtract(quantity));
        stock.setInvoicedValue(remainingValue);
        stock.setAdjustedValue(BigDecimal.ZERO);
        stock.setUpdatedBy(loggedInUser);
        updateAverageRate(stock);
        stockRepository.save(stock);
        createStockLedgerEntry(warehouseId, itemId, StockRefType.VENDOR_INVOICE_CONFIRMATION,
                invoiceId, BigDecimal.ZERO, BigDecimal.ZERO, stock.getQuantity(), rate, value.negate(),
                "Vendor invoice stock confirmation reversed", loggedInUser);
    }

    public BigDecimal getMovementValue(Stock stock, BigDecimal quantity) {
        validatePositiveQuantity(quantity);
        BigDecimal totalQuantity = valuedQuantity(stock);
        BigDecimal totalValue = valuedValue(stock);
        if (totalQuantity.signum() <= 0 || totalValue.signum() < 0 || quantity.compareTo(totalQuantity) > 0) {
            throw new IllegalArgumentException("Valued stock quantity or valuation is invalid");
        }
        // Divide the pool value directly, rather than multiplying a rounded unit rate.
        // For a partial movement the exact fraction is no greater than the pool;
        // HALF_UP to the pool's four-decimal scale therefore cannot exceed it.
        return quantity.compareTo(totalQuantity) == 0
                ? totalValue
                : totalValue.multiply(quantity).divide(totalQuantity, 4, RoundingMode.HALF_UP);
    }

    public BigDecimal valuedQuantity(Stock stock) {
        return stock.getInvoicedQuantity().add(stock.getAdjustedQuantity());
    }

    public BigDecimal valuedValue(Stock stock) {
        return stock.getValuedStockValue();
    }

    private void removeValuedStock(Stock stock, BigDecimal quantity, BigDecimal amount) {
        BigDecimal adjustedRemoved = quantity.min(stock.getAdjustedQuantity());
        BigDecimal remainingValue = valuedValue(stock).subtract(amount);
        if (amount.signum() < 0 || remainingValue.signum() < 0) {
            throw new IllegalArgumentException("Movement value exceeds the valued stock balance");
        }
        stock.setAdjustedQuantity(stock.getAdjustedQuantity().subtract(adjustedRemoved));
        stock.setInvoicedQuantity(stock.getInvoicedQuantity().subtract(quantity.subtract(adjustedRemoved)));
        stock.setInvoicedValue(remainingValue);
        stock.setAdjustedValue(BigDecimal.ZERO);
        updateAverageRate(stock);
    }

    private void updateAverageRate(Stock stock) {
        BigDecimal quantity = valuedQuantity(stock);
        BigDecimal value = valuedValue(stock);
        if (quantity.signum() < 0 || value.signum() < 0 || (quantity.signum() == 0 && value.signum() != 0)) {
            throw new IllegalArgumentException("Valued stock balance is invalid");
        }
        if (quantity.signum() == 0) {
            stock.setAvgRate(BigDecimal.ZERO);
            stock.setInvoicedValue(BigDecimal.ZERO);
            stock.setAdjustedValue(BigDecimal.ZERO);
        } else {
            stock.setAvgRate(value.divide(quantity, 4, RoundingMode.HALF_UP));
            BigDecimal invoicedValue = value.multiply(stock.getInvoicedQuantity())
                    .divide(quantity, 4, RoundingMode.HALF_UP);
            stock.setInvoicedValue(invoicedValue);
            stock.setAdjustedValue(value.subtract(invoicedValue));
        }
    }

    private void validatePositiveQuantity(BigDecimal quantity) {
        if (quantity == null || quantity.signum() <= 0 || quantity.stripTrailingZeros().scale() > 4) {
            throw new IllegalArgumentException("Quantity must be positive with at most four decimal places");
        }
    }

    private void createReservationLedgerEntry(Stock stock, BigDecimal reservationChange,
                                              StockRefType type, String loggedInUser) {
        StockLedger ledger = new StockLedger();
        ledger.setWarehouseId(stock.getWarehouseId());
        ledger.setOrganizationId(warehouseRepository.findById(stock.getWarehouseId())
                .orElseThrow(() -> new IllegalArgumentException("Warehouse not found")).getOrganizationId());
        ledger.setItemId(stock.getItemId());
        ledger.setRefType(type);
        ledger.setRefId(UUID.randomUUID().getMostSignificantBits() & Long.MAX_VALUE);
        ledger.setTxnDate(LocalDateTime.now());
        ledger.setQtyIn(BigDecimal.ZERO);
        ledger.setQtyOut(BigDecimal.ZERO);
        ledger.setBalanceAfter(stock.getQuantity());
        ledger.setReservationChange(reservationChange);
        ledger.setRate(BigDecimal.ZERO);
        ledger.setAmount(BigDecimal.ZERO);
        ledger.setRemarks("Reserved quantity after transaction: " + stock.getReservedQuantity());
        ledger.setCreatedBy(loggedInUser);
        ledger.setUpdatedBy(loggedInUser);
        stockLedgerRepository.save(ledger);
    }

    private void createStockLedgerEntry(Long warehouseId, Long itemId, StockRefType refType, Long refId,
                                       BigDecimal qtyIn, BigDecimal qtyOut, BigDecimal balanceAfter,
                                       BigDecimal rate, BigDecimal amount, String remarks, String loggedInUser) {
        createStockLedgerEntry(warehouseId, itemId, refType, refId, qtyIn, qtyOut, balanceAfter,
                rate, amount, remarks, loggedInUser, null, null);
    }

    private void createStockLedgerEntry(Long warehouseId, Long itemId, StockRefType refType, Long refId,
                                       BigDecimal qtyIn, BigDecimal qtyOut, BigDecimal balanceAfter,
                                       BigDecimal rate, BigDecimal amount, String remarks, String loggedInUser,
                                       Long destinationWarehouseId, Long projectId) {

        StockLedger ledger = new StockLedger();
        ledger.setWarehouseId(warehouseId);
        warehouseRepository.findById(warehouseId)
                .ifPresent(warehouse -> ledger.setOrganizationId(warehouse.getOrganizationId()));
        ledger.setDestinationWarehouseId(destinationWarehouseId);
        ledger.setItemId(itemId);
        ledger.setProjectId(projectId);
        ledger.setRefType(refType);
        ledger.setRefId(refId);
        ledger.setTxnDate(LocalDateTime.now());
        ledger.setQtyIn(qtyIn);
        ledger.setQtyOut(qtyOut);
        ledger.setBalanceAfter(balanceAfter);
        ledger.setRate(rate);
        ledger.setAmount(amount);
        ledger.setRemarks(remarks);
        ledger.setCreatedBy(loggedInUser);
        ledger.setUpdatedBy(loggedInUser);

        stockLedgerRepository.save(ledger);
    }

    // ====================== VALIDATION METHODS ======================

    private void validateAddStockParams(Long warehouseId, Long itemId, BigDecimal quantity,
                                       BigDecimal rate, StockRefType refType, Long refId, String loggedInUser) {
        ValidationService.validate(warehouseId, "Warehouse ID");
        ValidationService.validate(itemId, "Item ID");
        ValidationService.validate(quantity, "Quantity");
        ValidationService.validate(rate, "Rate");
        ValidationService.validate(refType, "Reference Type");
        ValidationService.validate(refId, "Reference ID");
        ValidationService.validate(loggedInUser, "Logged in user");

        validatePositiveQuantity(quantity);
        if (rate.compareTo(BigDecimal.ZERO) < 0) {
            throw new IllegalArgumentException("Rate cannot be negative");
        }
    }

    private void validateDeductStockParams(Long warehouseId, Long itemId, BigDecimal quantity,
                                          StockRefType refType, Long refId, String loggedInUser) {
        ValidationService.validate(warehouseId, "Warehouse ID");
        ValidationService.validate(itemId, "Item ID");
        ValidationService.validate(quantity, "Quantity");
        ValidationService.validate(refType, "Reference Type");
        ValidationService.validate(refId, "Reference ID");
        ValidationService.validate(loggedInUser, "Logged in user");

        validatePositiveQuantity(quantity);
    }

    private void validateAdjustStockParams(Long warehouseId, Long itemId, BigDecimal quantity,
                                          Boolean increase, String loggedInUser) {
        ValidationService.validate(warehouseId, "Warehouse ID");
        ValidationService.validate(itemId, "Item ID");
        ValidationService.validate(quantity, "Quantity");
        ValidationService.validate(increase, "Increase flag");
        ValidationService.validate(loggedInUser, "Logged in user");

        validatePositiveQuantity(quantity);
    }
}
