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
    public void addStock(Long warehouseId, Long itemId, BigDecimal quantity, BigDecimal rate,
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

        BigDecimal addedValue = quantity.multiply(rate);
        BigDecimal newQuantity = stock.getQuantity().add(quantity);

        if (refType == StockRefType.DIRECT_EXPENSE_PURCHASE) {
            stock.setInvoicedQuantity(stock.getInvoicedQuantity().add(quantity));
            stock.setInvoicedValue(stock.getInvoicedValue().add(addedValue));
            updateAverageRate(stock);
        }

        stock.setQuantity(newQuantity);
        stock.setUpdatedBy(loggedInUser);
        stock = stockRepository.save(stock);

        // Create stock ledger entry
        createStockLedgerEntry(warehouseId, itemId, refType, refId, quantity, BigDecimal.ZERO,
                              stock.getQuantity(), rate, quantity.multiply(rate), remarks, loggedInUser);

        log.info("Stock added: Warehouse={}, Item={}, Qty={}, Rate={}, NewBalance={}",
                warehouseId, itemId, quantity, rate, stock.getQuantity());
    }

    /**
     * Deduct stock from warehouse with negative stock prevention
     */
    @Transactional
    public void deductStock(Long warehouseId, Long itemId, BigDecimal quantity,
                           StockRefType refType, Long refId, String remarks, String loggedInUser) {
        deductStock(warehouseId, itemId, quantity, refType, refId, remarks, loggedInUser, null);
    }

    @Transactional
    public void deductStock(Long warehouseId, Long itemId, BigDecimal quantity,
                           StockRefType refType, Long refId, String remarks, String loggedInUser,
                           Long projectId) {

        validateDeductStockParams(warehouseId, itemId, quantity, refType, refId, loggedInUser);

        // Find existing stock
        Stock stock = stockRepository.findForUpdate(warehouseId, itemId)
            .orElseThrow(() -> new IllegalArgumentException(
                "No stock available for item " + itemId + " in warehouse " + warehouseId));

        boolean invoicedMovement = refType != StockRefType.GRN;
        BigDecimal availableQty = invoicedMovement
                ? stock.getInvoicedQuantity().subtract(stock.getReservedQuantity())
                : stock.getQuantity().subtract(stock.getInvoicedQuantity());
        if (availableQty.compareTo(quantity) < 0) {
            throw new IllegalArgumentException(
                String.format("Insufficient %s stock. Available: %s, Requested: %s",
                        invoicedMovement ? "invoiced" : "uninvoiced", availableQty, quantity));
        }

        BigDecimal newQuantity = stock.getQuantity().subtract(quantity);
        BigDecimal movementAmount = BigDecimal.ZERO;
        BigDecimal movementRate = stock.getAvgRate();
        if (invoicedMovement) {
            BigDecimal invoicedQuantity = stock.getInvoicedQuantity();
            if (invoicedQuantity.signum() <= 0 || stock.getInvoicedValue().signum() < 0) {
                throw new IllegalArgumentException("Invoice-confirmed stock valuation is invalid");
            }
            movementRate = stock.getInvoicedValue().divide(invoicedQuantity, 4, RoundingMode.HALF_UP);
            movementAmount = quantity.compareTo(invoicedQuantity) == 0
                    ? stock.getInvoicedValue()
                    : quantity.multiply(movementRate).setScale(4, RoundingMode.HALF_UP);
            stock.setInvoicedQuantity(invoicedQuantity.subtract(quantity));
            stock.setInvoicedValue(stock.getInvoicedValue().subtract(movementAmount).max(BigDecimal.ZERO));
            updateAverageRate(stock);
        }
        stock.setQuantity(newQuantity);
        stock.setUpdatedBy(loggedInUser);
        stock = stockRepository.save(stock);

        createStockLedgerEntry(warehouseId, itemId, refType, refId, BigDecimal.ZERO, quantity,
                stock.getQuantity(), movementRate, movementAmount, remarks, loggedInUser, null, projectId);

        log.info("Stock deducted: Warehouse={}, Item={}, Qty={}, NewBalance={}",
                warehouseId, itemId, quantity, stock.getQuantity());
    }

    /**
     * Transfer stock between warehouses
     */
    @Transactional
    public void transferStock(Long fromWarehouseId, Long toWarehouseId, Long itemId,
                             BigDecimal quantity, Long refId, String remarks, String loggedInUser) {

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

        BigDecimal availableQty = sourceStock.getInvoicedQuantity().subtract(sourceStock.getReservedQuantity());
        if (availableQty.compareTo(quantity) < 0) {
            throw new IllegalArgumentException(String.format(
                    "Only invoiced stock can be transferred. Requested quantity: %s, invoiced available quantity: %s, uninvoiced physical quantity: %s.",
                    quantity, availableQty.max(BigDecimal.ZERO),
                    sourceStock.getQuantity().subtract(sourceStock.getInvoicedQuantity()).max(BigDecimal.ZERO)));
        }

        BigDecimal transferRate = sourceStock.getInvoicedValue()
                .divide(sourceStock.getInvoicedQuantity(), 4, RoundingMode.HALF_UP);
        BigDecimal transferValue = quantity.compareTo(sourceStock.getInvoicedQuantity()) == 0
                ? sourceStock.getInvoicedValue()
                : quantity.multiply(transferRate).setScale(4, RoundingMode.HALF_UP);

        sourceStock.setQuantity(sourceStock.getQuantity().subtract(quantity));
        sourceStock.setInvoicedQuantity(sourceStock.getInvoicedQuantity().subtract(quantity));
        sourceStock.setInvoicedValue(sourceStock.getInvoicedValue().subtract(transferValue).max(BigDecimal.ZERO));
        sourceStock.setUpdatedBy(loggedInUser);
        updateAverageRate(sourceStock);
        stockRepository.save(sourceStock);

        destinationStock.setQuantity(destinationStock.getQuantity().add(quantity));
        destinationStock.setInvoicedQuantity(destinationStock.getInvoicedQuantity().add(quantity));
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
    public void adjustStock(Long warehouseId, Long itemId, BigDecimal quantity,
                           Boolean increase, BigDecimal adjustmentRate, Long refId,
                           String remarks, String loggedInUser) {

        validateAdjustStockParams(warehouseId, itemId, quantity, increase, loggedInUser);

        if (increase) {
            // Adjusted-in stock remains separate from vendor-invoiced GRN stock.
            BigDecimal rate = adjustmentRate;
            if (rate == null || rate.signum() <= 0) {
                throw new IllegalArgumentException("Stock increase adjustment requires a positive valuation rate");
            }

            addStock(warehouseId, itemId, quantity, rate, StockRefType.ADJUSTMENT,
                    refId, "Stock increase adjustment: " + remarks, loggedInUser);
        } else {
            deductStock(warehouseId, itemId, quantity, StockRefType.ADJUSTMENT,
                       refId, "Stock decrease adjustment: " + remarks, loggedInUser);
        }

        log.info("Stock adjusted: Warehouse={}, Item={}, Qty={}, Increase={}",
                warehouseId, itemId, quantity, increase);
    }

    /**
     * Reserve stock for future allocation
     */
    @Transactional
    public void reserveStock(Long warehouseId, Long itemId, BigDecimal quantity, String loggedInUser) {
        Stock stock = stockRepository.findForUpdate(warehouseId, itemId)
            .orElseThrow(() -> new IllegalArgumentException("Stock not found"));

        BigDecimal availableQty = stock.getInvoicedQuantity().subtract(stock.getReservedQuantity());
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
        BigDecimal uninvoicedQuantity = stock.getQuantity().subtract(stock.getInvoicedQuantity());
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
        Stock stock = stockRepository.findForUpdate(warehouseId, itemId)
                .orElseThrow(() -> new IllegalArgumentException("GRN warehouse stock not found"));
        BigDecimal value = quantity.multiply(rate).setScale(4, RoundingMode.HALF_UP);
        if (stock.getInvoicedQuantity().compareTo(quantity) < 0
                || stock.getInvoicedValue().compareTo(value) < 0) {
            throw new IllegalArgumentException("Vendor invoice stock value can no longer be reversed");
        }
        stock.setInvoicedQuantity(stock.getInvoicedQuantity().subtract(quantity));
        stock.setInvoicedValue(stock.getInvoicedValue().subtract(value));
        stock.setUpdatedBy(loggedInUser);
        updateAverageRate(stock);
        stockRepository.save(stock);
        createStockLedgerEntry(warehouseId, itemId, StockRefType.VENDOR_INVOICE_CONFIRMATION,
                invoiceId, BigDecimal.ZERO, BigDecimal.ZERO, stock.getQuantity(), rate, value.negate(),
                "Vendor invoice stock confirmation reversed", loggedInUser);
    }

    public BigDecimal getMovementValue(Stock stock, BigDecimal quantity) {
        if (stock.getInvoicedQuantity().signum() <= 0) {
            throw new IllegalArgumentException("No invoice-confirmed stock is available");
        }
        return quantity.compareTo(stock.getInvoicedQuantity()) == 0
                ? stock.getInvoicedValue()
                : quantity.multiply(stock.getInvoicedValue()
                        .divide(stock.getInvoicedQuantity(), 4, RoundingMode.HALF_UP))
                        .setScale(4, RoundingMode.HALF_UP);
    }

    private void updateAverageRate(Stock stock) {
        if (stock.getInvoicedQuantity().signum() == 0) {
            stock.setAvgRate(BigDecimal.ZERO);
        } else {
            stock.setAvgRate(stock.getInvoicedValue()
                    .divide(stock.getInvoicedQuantity(), 4, RoundingMode.HALF_UP));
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
        ledger.setRefId(System.currentTimeMillis());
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

        if (quantity.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("Quantity must be greater than zero");
        }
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

        if (quantity.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("Quantity must be greater than zero");
        }
    }

    private void validateAdjustStockParams(Long warehouseId, Long itemId, BigDecimal quantity,
                                          Boolean increase, String loggedInUser) {
        ValidationService.validate(warehouseId, "Warehouse ID");
        ValidationService.validate(itemId, "Item ID");
        ValidationService.validate(quantity, "Quantity");
        ValidationService.validate(increase, "Increase flag");
        ValidationService.validate(loggedInUser, "Logged in user");

        if (quantity.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("Quantity must be greater than zero");
        }
    }
}
