package com.rem.backend.warehousemanagement.service;

import com.rem.backend.accountingmanagement.service.JournalEntryService;
import com.rem.backend.warehousemanagement.dto.StockAdjustmentRequestDTO;
import com.rem.backend.warehousemanagement.dto.StockSummaryDTO;
import com.rem.backend.warehousemanagement.dto.StockTransferRequestDTO;
import com.rem.backend.warehousemanagement.entity.Stock;
import com.rem.backend.warehousemanagement.entity.Warehouse;
import com.rem.backend.purchasemanagement.repository.ItemsRepo;
import com.rem.backend.warehousemanagement.repo.StockRepository;
import com.rem.backend.warehousemanagement.repo.WarehouseRepository;
import com.rem.backend.utility.ResponseMapper;
import com.rem.backend.utility.Responses;
import com.rem.backend.utility.ValidationService;
import jakarta.transaction.Transactional;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.interceptor.TransactionAspectSupport;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class StockService {

    private final StockRepository stockRepository;
    private final InventoryService inventoryService;
    private final WarehouseRepository warehouseRepository;
    private final ItemsRepo itemsRepo;
    private final JournalEntryService journalEntryService;

    public Map<String, Object> getStockByWarehouse(Long warehouseId, Pageable pageable) {
        try {
            ValidationService.validate(warehouseId, "Warehouse ID");

            Page<Stock> stocks = stockRepository.findByWarehouseId(warehouseId, pageable);

            return ResponseMapper.buildResponse(Responses.SUCCESS, stocks);

        } catch (IllegalArgumentException e) {
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }

    public Map<String, Object> getStockByItem(Long itemId, Pageable pageable) {
        try {
            ValidationService.validate(itemId, "Item ID");

            Page<Stock> stocks = stockRepository.findByItemId(itemId, pageable);

            return ResponseMapper.buildResponse(Responses.SUCCESS, stocks);

        } catch (IllegalArgumentException e) {
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }

    public Map<String, Object> getStockByWarehouseAndItem(Long warehouseId, Long itemId) {
        try {
            ValidationService.validate(warehouseId, "Warehouse ID");
            ValidationService.validate(itemId, "Item ID");

            Stock stock = stockRepository.findByWarehouseIdAndItemId(warehouseId, itemId)
                .orElse(null);

            return ResponseMapper.buildResponse(Responses.SUCCESS, stock);

        } catch (IllegalArgumentException e) {
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }

    public Map<String, Object> getAvailableStockByWarehouse(Long warehouseId) {
        try {
            ValidationService.validate(warehouseId, "Warehouse ID");

            List<Stock> stocks = stockRepository.findAvailableStockByWarehouse(warehouseId);
            List<StockSummaryDTO> summaries = stocks.stream()
                    .map(this::convertToSummaryDTO)
                    .collect(Collectors.toList());

            return ResponseMapper.buildResponse(Responses.SUCCESS, summaries);

        } catch (IllegalArgumentException e) {
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }

    public Map<String, Object> getAvailableStockByItem(Long itemId) {
        try {
            ValidationService.validate(itemId, "Item ID");

            List<Stock> stocks = stockRepository.findAvailableStockByItem(itemId);
            List<StockSummaryDTO> summaries = stocks.stream()
                    .map(this::convertToSummaryDTO)
                    .collect(Collectors.toList());

            return ResponseMapper.buildResponse(Responses.SUCCESS, summaries);

        } catch (IllegalArgumentException e) {
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }

    public Map<String, Object> getInventorySummary(Long warehouseId) {
        try {
            ValidationService.validate(warehouseId, "Warehouse ID");

            List<Stock> stocks = stockRepository.findByWarehouseId(warehouseId);

            List<StockSummaryDTO> summaries = stocks.stream()
                .filter(stock -> stock.getQuantity().compareTo(BigDecimal.ZERO) > 0)
                .map(this::convertToSummaryDTO)
                .collect(Collectors.toList());

            return ResponseMapper.buildResponse(Responses.SUCCESS, summaries);

        } catch (IllegalArgumentException e) {
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }

    public Map<String, Object> getTotalQuantityByItem(Long itemId) {
        try {
            ValidationService.validate(itemId, "Item ID");

            BigDecimal totalQuantity = stockRepository.getTotalQuantityByItem(itemId);

            return ResponseMapper.buildResponse(Responses.SUCCESS, Map.of(
                "itemId", itemId,
                "totalQuantity", totalQuantity
            ));

        } catch (IllegalArgumentException e) {
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }

    public Map<String, Object> getLowStockItems(BigDecimal threshold) {
        try {
            if (threshold == null) {
                threshold = BigDecimal.valueOf(10); // Default threshold
            }

            List<Stock> lowStockItems = stockRepository.findLowStockItems(threshold);

            return ResponseMapper.buildResponse(Responses.SUCCESS, lowStockItems);

        } catch (Exception e) {
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }

    @Transactional
    public Map<String, Object> adjustStock(StockAdjustmentRequestDTO request, String loggedInUser) {
        try {
            ValidationService.validate(loggedInUser, "Logged in user");
            validateStockAdjustmentRequest(request);

            Warehouse warehouse = warehouseRepository.findById(request.getWarehouseId())
                    .orElseThrow(() -> new IllegalArgumentException("Warehouse not found"));
            if (!Boolean.TRUE.equals(warehouse.getActive())) {
                throw new IllegalArgumentException("Cannot adjust stock in an inactive warehouse");
            }
            if (!itemsRepo.findById(request.getItemId())
                    .filter(item -> item.getOrganizationId().equals(warehouse.getOrganizationId()))
                    .isPresent()) {
                throw new IllegalArgumentException("Item not found or does not belong to the warehouse organization");
            }

            Long refId = UUID.randomUUID().getMostSignificantBits() & Long.MAX_VALUE;

            BigDecimal amount = inventoryService.adjustStock(
                request.getWarehouseId(),
                request.getItemId(),
                request.getQuantity(),
                request.getIncrease(),
                request.getRate(),
                refId,
                request.getRemarks(),
                loggedInUser
            );

            // Book the inventory adjustment against inventory gain or loss.
            journalEntryService.createJournalEntryForStockAdjustment(
                warehouse.getOrganizationId(),
                request.getWarehouseId(),
                request.getItemId(),
                refId,
                amount.doubleValue(),
                request.getIncrease(),
                loggedInUser
            );

            return ResponseMapper.buildResponse(Responses.SUCCESS, amount.signum() == 0
                    ? "Stock adjusted successfully. No journal entry was required for the zero-value adjustment."
                    : "Stock adjusted successfully");

        } catch (IllegalArgumentException e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }

    @Transactional
    public Map<String, Object> transferStock(StockTransferRequestDTO request, String loggedInUser) {
        try {
            ValidationService.validate(loggedInUser, "Logged in user");
            validateStockTransferRequest(request);

            Warehouse sourceWarehouse = warehouseRepository.findById(request.getFromWarehouseId())
                    .orElseThrow(() -> new IllegalArgumentException("Source warehouse not found"));
            Warehouse destinationWarehouse = warehouseRepository.findById(request.getToWarehouseId())
                    .orElseThrow(() -> new IllegalArgumentException("Destination warehouse not found"));
            if (!Boolean.TRUE.equals(sourceWarehouse.getActive())
                    || !Boolean.TRUE.equals(destinationWarehouse.getActive())) {
                throw new IllegalArgumentException("Both warehouses must be active to transfer stock");
            }
            if (!sourceWarehouse.getOrganizationId().equals(destinationWarehouse.getOrganizationId())) {
                throw new IllegalArgumentException("Warehouse transfers must remain within the same organization");
            }
            if (!itemsRepo.findById(request.getItemId())
                    .filter(item -> item.getOrganizationId().equals(sourceWarehouse.getOrganizationId()))
                    .isPresent()) {
                throw new IllegalArgumentException("Item not found or does not belong to the warehouse organization");
            }

            inventoryService.transferStock(
                request.getFromWarehouseId(),
                request.getToWarehouseId(),
                request.getItemId(),
                request.getQuantity(),
                UUID.randomUUID().getMostSignificantBits() & Long.MAX_VALUE,
                request.getRemarks(),
                loggedInUser
            );

            return ResponseMapper.buildResponse(Responses.SUCCESS, "Stock transferred successfully");

        } catch (IllegalArgumentException e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }

    @Transactional
    public Map<String, Object> reserveStock(Long warehouseId, Long itemId, BigDecimal quantity, String loggedInUser) {
        try {
            ValidationService.validate(warehouseId, "Warehouse ID");
            ValidationService.validate(itemId, "Item ID");
            ValidationService.validate(quantity, "Quantity");
            ValidationService.validate(loggedInUser, "Logged in user");

            if (quantity.compareTo(BigDecimal.ZERO) <= 0) {
                throw new IllegalArgumentException("Quantity must be greater than zero");
            }

            inventoryService.reserveStock(warehouseId, itemId, quantity, loggedInUser);

            return ResponseMapper.buildResponse(Responses.SUCCESS, "Stock reserved successfully");

        } catch (IllegalArgumentException e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }

    @Transactional
    public Map<String, Object> releaseReservedStock(Long warehouseId, Long itemId, BigDecimal quantity, String loggedInUser) {
        try {
            ValidationService.validate(warehouseId, "Warehouse ID");
            ValidationService.validate(itemId, "Item ID");
            ValidationService.validate(quantity, "Quantity");
            ValidationService.validate(loggedInUser, "Logged in user");

            if (quantity.compareTo(BigDecimal.ZERO) <= 0) {
                throw new IllegalArgumentException("Quantity must be greater than zero");
            }

            inventoryService.releaseReservedStock(warehouseId, itemId, quantity, loggedInUser);

            return ResponseMapper.buildResponse(Responses.SUCCESS, "Reserved stock released successfully");

        } catch (IllegalArgumentException e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }

    // ====================== PRIVATE HELPER METHODS ======================

    private StockSummaryDTO convertToSummaryDTO(Stock stock) {
        StockSummaryDTO summary = new StockSummaryDTO();
        summary.setWarehouseId(stock.getWarehouseId());
        summary.setItemId(stock.getItemId());
        itemsRepo.findById(stock.getItemId()).ifPresent(item -> summary.setItemName(item.getName()));
        BigDecimal valuedQuantity = inventoryService.valuedQuantity(stock);
        BigDecimal issuableQuantity = valuedQuantity.subtract(stock.getReservedQuantity()).max(BigDecimal.ZERO);
        BigDecimal uninvoicedQuantity = stock.getQuantity().subtract(valuedQuantity).max(BigDecimal.ZERO);
        BigDecimal issuableValue = valuedQuantity.signum() > 0
                ? inventoryService.valuedValue(stock).multiply(issuableQuantity)
                    .divide(valuedQuantity, 4, RoundingMode.HALF_UP)
                : BigDecimal.ZERO;
        summary.setQuantity(stock.getQuantity());
        summary.setPhysicalQuantity(stock.getQuantity());
        summary.setInvoicedQuantity(stock.getInvoicedQuantity());
        summary.setAdjustedQuantity(stock.getAdjustedQuantity());
        summary.setUninvoicedQuantity(uninvoicedQuantity);
        summary.setIssuableQuantity(issuableQuantity);
        summary.setReservedQuantity(stock.getReservedQuantity());
        summary.setAvailableQuantity(issuableQuantity);
        summary.setAvgRate(stock.getAvgRate());
        summary.setAverageRate(stock.getAvgRate());
        summary.setTotalValue(issuableValue);
        summary.setInvoiceConfirmedAverageRate(stock.getAvgRate());
        summary.setInvoiceConfirmedStockValue(issuableValue);
        summary.setConfirmedOrExpenseQuantity(stock.getInvoicedQuantity());
        summary.setConfirmedOrExpenseAllocatedValue(stock.getInvoicedValue());
        summary.setAdjustedStockValue(stock.getAdjustedValue());
        summary.setValuedStockValue(inventoryService.valuedValue(stock));
        summary.setPhysicalStockStatus(stock.getQuantity().signum() > 0 ? "IN_STOCK" : "OUT_OF_STOCK");
        return summary;
    }

    private void validateStockAdjustmentRequest(StockAdjustmentRequestDTO request) {
        ValidationService.validate(request.getWarehouseId(), "Warehouse ID");
        ValidationService.validate(request.getItemId(), "Item ID");
        ValidationService.validate(request.getQuantity(), "Quantity");
        ValidationService.validate(request.getIncrease(), "Increase flag");

        if (Boolean.TRUE.equals(request.getIncrease())) {
            ValidationService.validate(request.getRate(), "Adjustment rate");
            if (request.getRate().signum() <= 0) {
                throw new IllegalArgumentException("Adjustment-in requires a positive cost valuation rate");
            }
            if (request.getRate().stripTrailingZeros().scale() > 4) {
                throw new IllegalArgumentException("Adjustment rate cannot have more than four decimal places");
            }
            if (request.getQuantity().multiply(request.getRate()).setScale(4, RoundingMode.HALF_UP).signum() == 0) {
                throw new IllegalArgumentException("Adjustment value must be at least 0.0001");
            }
        }

        if (request.getQuantity().compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("Quantity must be greater than zero");
        }
    }

    private void validateStockTransferRequest(StockTransferRequestDTO request) {
        ValidationService.validate(request.getFromWarehouseId(), "From Warehouse ID");
        ValidationService.validate(request.getToWarehouseId(), "To Warehouse ID");
        ValidationService.validate(request.getItemId(), "Item ID");
        ValidationService.validate(request.getQuantity(), "Quantity");

        if (request.getQuantity().compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("Quantity must be greater than zero");
        }
        if (request.getFromWarehouseId().equals(request.getToWarehouseId())) {
            throw new IllegalArgumentException("Source and destination warehouses cannot be the same");
        }
    }
}
