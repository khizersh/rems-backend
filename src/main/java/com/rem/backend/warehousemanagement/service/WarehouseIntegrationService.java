package com.rem.backend.warehousemanagement.service;

import com.rem.backend.accountingmanagement.service.JournalEntryService;
import com.rem.backend.purchasemanagement.entity.expense.Expense;
import com.rem.backend.warehousemanagement.dto.ExpenseItemRequestDTO;
import com.rem.backend.warehousemanagement.entity.ExpenseItem;
import com.rem.backend.warehousemanagement.entity.Stock;
import com.rem.backend.warehousemanagement.entity.Warehouse;
import com.rem.backend.enums.ReceiptType;
import com.rem.backend.enums.StockRefType;
import com.rem.backend.purchasemanagement.entity.grn.Grn;
import com.rem.backend.purchasemanagement.entity.grn.GrnItems;
import com.rem.backend.purchasemanagement.repository.ExpenseRepo;
import com.rem.backend.purchasemanagement.repository.ItemsRepo;
import com.rem.backend.projectmanagement.entity.Project;
import com.rem.backend.projectmanagement.repository.ProjectRepo;
import com.rem.backend.warehousemanagement.repo.ExpenseItemRepository;
import com.rem.backend.warehousemanagement.repo.StockRepository;
import com.rem.backend.warehousemanagement.repo.WarehouseRepository;
import com.rem.backend.utility.ResponseMapper;
import com.rem.backend.utility.Responses;
import com.rem.backend.utility.ValidationService;
import jakarta.transaction.Transactional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.interceptor.TransactionAspectSupport;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class WarehouseIntegrationService {

    private final InventoryService inventoryService;
    private final ExpenseItemRepository expenseItemRepository;
    private final ExpenseRepo expenseRepo;
    private final WarehouseRepository warehouseRepository;
    private final StockRepository stockRepository;
    private final ProjectRepo projectRepo;
    private final ItemsRepo itemsRepo;
    private final JournalEntryService journalEntryService;

    /**
     * Process GRN approval and add stock to warehouse if receipt type is STOCK
     */
    @Transactional
    public void processGrnApproval(Grn grn, List<GrnItems> grnItems, String loggedInUser) {
        try {
            if (grn.getReceiptType() == ReceiptType.STOCK && grn.getWarehouseId() != null) {

                for (GrnItems grnItem : grnItems) {
                    // For GRN, we might not have rate info in GrnItems, use zero or get from PO
                    BigDecimal rate = BigDecimal.ZERO; // You might want to fetch this from PO items

                    inventoryService.addStock(
                        grn.getWarehouseId(),
                        grnItem.getItemId(),
                        BigDecimal.valueOf(grnItem.getQuantityReceived()),
                        rate,
                        StockRefType.GRN,
                        grnItem.getId(),
                        "Stock received from GRN: " + grn.getGrnNumber(),
                        loggedInUser
                    );
                }

                log.info("GRN processed for warehouse stock: GRN={}, Warehouse={}", grn.getId(), grn.getWarehouseId());

            } else if (grn.getReceiptType() == ReceiptType.DIRECT) {
                // Direct consumption - no stock entry needed
                // Construction amount will be updated when vendor payment is made
                log.info("GRN processed for direct consumption: GRN={}, Project={}", grn.getId(), grn.getDirectProjectId());
            }

        } catch (Exception e) {
            log.error("Error processing GRN approval: {}", e.getMessage());
            throw new RuntimeException("Failed to process GRN approval: " + e.getMessage());
        }
    }

    /**
     * Process GRN approval with rate from PO items
     */
    @Transactional
    public void processGrnApprovalWithRate(Grn grn, List<GrnItems> grnItems, Map<Long, Double> itemRateMap, String loggedInUser) {
        try {
            if (grn.getReceiptType() == ReceiptType.STOCK && grn.getWarehouseId() != null) {

                for (GrnItems grnItem : grnItems) {
                    BigDecimal rate = BigDecimal.ZERO;
                    if (itemRateMap != null && itemRateMap.containsKey(grnItem.getPoItemId())) {
                        rate = BigDecimal.valueOf(itemRateMap.get(grnItem.getPoItemId()));
                    }

                    inventoryService.addStock(
                        grn.getWarehouseId(),
                        grnItem.getItemId(),
                        BigDecimal.valueOf(grnItem.getQuantityReceived()),
                        rate,
                        StockRefType.GRN,
                        grnItem.getId(),
                        "Stock received from GRN: " + grn.getGrnNumber(),
                        loggedInUser
                    );
                }

                log.info("GRN processed for warehouse stock with rates: GRN={}, Warehouse={}", grn.getId(), grn.getWarehouseId());

            } else if (grn.getReceiptType() == ReceiptType.DIRECT) {
                // Direct consumption - no stock entry needed
                // Construction amount will be updated when vendor payment is made
                log.info("GRN processed for direct consumption: GRN={}, Project={}", grn.getId(), grn.getDirectProjectId());
            }

        } catch (Exception e) {
            log.error("Error processing GRN approval with rate: {}", e.getMessage());
            throw new RuntimeException("Failed to process GRN approval: " + e.getMessage());
        }
    }

    /**
     * Reverse GRN stock entries when GRN is updated or cancelled.
     * This deducts previously added stock for each GRN item from the warehouse.
     */
    @Transactional
    public void reverseGrnStock(Grn grn, List<GrnItems> grnItems, String loggedInUser) {
        try {
            if (grn.getReceiptType() == ReceiptType.STOCK && grn.getWarehouseId() != null) {

                for (GrnItems grnItem : grnItems) {
                    if (grnItem.getQuantityReceived() != null && grnItem.getQuantityReceived() > 0) {
                        inventoryService.deductStock(
                            grn.getWarehouseId(),
                            grnItem.getItemId(),
                            BigDecimal.valueOf(grnItem.getQuantityReceived()),
                            StockRefType.GRN,
                            grnItem.getId(),
                            "Stock reversed from GRN update/cancel: " + grn.getGrnNumber(),
                            loggedInUser
                        );
                    }
                }

                log.info("GRN stock reversed: GRN={}, Warehouse={}", grn.getId(), grn.getWarehouseId());
            }

        } catch (Exception e) {
            log.error("Error reversing GRN stock: {}", e.getMessage());
            throw new RuntimeException("Failed to reverse GRN stock: " + e.getMessage());
        }
    }

    /**
     * Process expense items and add stock if stockEffect is true
     */
    @Transactional
    public Map<String, Object> processExpenseItems(ExpenseItemRequestDTO request, String loggedInUser) {
        try {
            ValidationService.validate(loggedInUser, "Logged in user");
            validateExpenseItemRequest(request);

            if (!expenseItemRepository.findByExpenseId(request.getExpenseId()).isEmpty()) {
                throw new IllegalArgumentException(
                        "Expense items have already been processed; replacing them requires a stock and journal reversal");
            }

            // Parent expense is needed to capitalise stock purchases into the Stock Inventory account
            Expense expense = expenseRepo.findById(request.getExpenseId()).orElse(null);

            for (ExpenseItemRequestDTO.ExpenseItemDTO itemDto : request.getExpenseItems()) {
                // Create expense item record
                ExpenseItem expenseItem = new ExpenseItem();
                expenseItem.setExpenseId(request.getExpenseId());
                expenseItem.setItemId(itemDto.getItemId());
                expenseItem.setUnitId(itemDto.getUnitId());
                expenseItem.setQuantity(itemDto.getQuantity());
                expenseItem.setRate(itemDto.getRate());
                expenseItem.setAmount(itemDto.getAmount());
                expenseItem.setWarehouseId(itemDto.getWarehouseId());
                expenseItem.setStockEffect(itemDto.getStockEffect());
                expenseItem.setCreatedBy(loggedInUser);
                expenseItem.setUpdatedBy(loggedInUser);

                expenseItem = expenseItemRepository.save(expenseItem);

                // Add stock if stockEffect is true and warehouseId is provided
                if (itemDto.getStockEffect() && itemDto.getWarehouseId() != null) {
                    inventoryService.addStock(
                        itemDto.getWarehouseId(),
                        itemDto.getItemId(),
                        itemDto.getQuantity(),
                        itemDto.getRate(),
                        StockRefType.DIRECT_EXPENSE_PURCHASE,
                        expenseItem.getId(),
                        "Stock from direct expense purchase - Expense ID: " + request.getExpenseId(),
                        loggedInUser
                    );

                    log.info("Stock added from expense: Expense={}, Item={}, Warehouse={}, Qty={}",
                            request.getExpenseId(), itemDto.getItemId(), itemDto.getWarehouseId(), itemDto.getQuantity());

                    // Capitalise the purchased material into Stock Inventory.
                    // The parent expense already booked the cost (DR Construction/Expense, CR Bank/Payable);
                    // this reclassifies that amount into the Stock Inventory asset (DR Stock Inventory, CR Construction/Expense).
                    if (expense != null) {
                        journalEntryService.reverseJournalEntryForWarehouseExpenseIssue(expense, expenseItem, loggedInUser);
                    }
                }
            }

            return ResponseMapper.buildResponse(Responses.SUCCESS, "Expense items processed successfully");

        } catch (IllegalArgumentException e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            log.error("Error processing expense items: {}", e.getMessage());
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }

    /**
     * Issue material from warehouse (deduct stock)
     */
    @Transactional
    public Map<String, Object> issueMaterial(Long warehouseId, Long itemId, BigDecimal quantity,
                                           Long projectId, String remarks, String loggedInUser) {
        try {
            ValidationService.validate(warehouseId, "Warehouse ID");
            ValidationService.validate(itemId, "Item ID");
            ValidationService.validate(quantity, "Quantity");
            ValidationService.validate(loggedInUser, "Logged in user");

            if (quantity.compareTo(BigDecimal.ZERO) <= 0) {
                throw new IllegalArgumentException("Quantity must be greater than zero");
            }
            if (quantity.stripTrailingZeros().scale() > 4) {
                throw new IllegalArgumentException("Quantity cannot have more than four decimal places");
            }

            Warehouse warehouse = warehouseRepository.findById(warehouseId)
                    .orElseThrow(() -> new IllegalArgumentException("Warehouse not found"));
            if (!Boolean.TRUE.equals(warehouse.getActive())) {
                throw new IllegalArgumentException("Cannot issue material from an inactive warehouse");
            }
            if (!itemsRepo.findById(itemId)
                    .filter(item -> item.getOrganizationId().equals(warehouse.getOrganizationId()))
                    .isPresent()) {
                throw new IllegalArgumentException("Item not found or does not belong to the warehouse organization");
            }
            Stock stock = stockRepository.findForUpdate(warehouseId, itemId)
                    .orElseThrow(() -> new IllegalArgumentException("No stock available for this item in the warehouse"));
            BigDecimal valuedQuantity = inventoryService.valuedQuantity(stock);
            BigDecimal issuableQuantity = valuedQuantity.subtract(stock.getReservedQuantity()).max(BigDecimal.ZERO);
            BigDecimal uninvoicedQuantity = stock.getQuantity().subtract(valuedQuantity).max(BigDecimal.ZERO);
            if (quantity.compareTo(issuableQuantity) > 0) {
                throw new IllegalArgumentException(String.format(
                        "Only valued stock can be issued. Requested quantity: %s, available valued quantity: %s, uninvoiced physical quantity: %s.",
                        quantity.stripTrailingZeros().toPlainString(),
                        issuableQuantity.stripTrailingZeros().toPlainString(),
                        uninvoicedQuantity.stripTrailingZeros().toPlainString()));
            }
            if (stock.getAvgRate() == null || stock.getAvgRate().signum() < 0
                    || valuedQuantity.signum() <= 0) {
                throw new IllegalArgumentException("Warehouse stock valuation is invalid");
            }
            Project project = null;
            if (projectId != null) {
                if (projectId <= 0) {
                    throw new IllegalArgumentException("Invalid project");
                }
                project = projectRepo.findActiveForUpdate(projectId, warehouse.getOrganizationId())
                        .orElseThrow(() -> new IllegalArgumentException("Project not found or does not belong to the warehouse organization"));
            }

            Long refId = UUID.randomUUID().getMostSignificantBits() & Long.MAX_VALUE;
            String materialIssueRemarks = "Material issue to project " + projectId +
                                        (remarks != null ? " - " + remarks : "");

            BigDecimal issueAmount = inventoryService.deductStock(
                warehouseId,
                itemId,
                quantity,
                StockRefType.MATERIAL_ISSUE,
                refId,
                materialIssueRemarks,
                loggedInUser,
                projectId
            );

            log.info("Material issued: Warehouse={}, Item={}, Qty={}, Project={}",
                    warehouseId, itemId, quantity, projectId);

            if (project != null) {
                project.setConstructionAmount(BigDecimal.valueOf(project.getConstructionAmount()).add(issueAmount).doubleValue());
                project.setTotalAmount(BigDecimal.valueOf(project.getTotalAmount()).add(issueAmount).doubleValue());
                project.setUpdatedBy(loggedInUser);
                projectRepo.save(project);
            }
            journalEntryService.createJournalEntryForMaterialIssue(
                    warehouse.getOrganizationId(), projectId, warehouseId, itemId, refId,
                    issueAmount, loggedInUser);

            return ResponseMapper.buildResponse(Responses.SUCCESS, "Material issued successfully");

        } catch (IllegalArgumentException e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            log.error("Error issuing material: {}", e.getMessage());
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }

    /**
     * Get expense items by expense ID
     */
    public Map<String, Object> getExpenseItems(Long expenseId) {
        try {
            ValidationService.validate(expenseId, "Expense ID");

            List<ExpenseItem> expenseItems = expenseItemRepository.findByExpenseId(expenseId);

            return ResponseMapper.buildResponse(Responses.SUCCESS, expenseItems);

        } catch (IllegalArgumentException e) {
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }

    /**
     * Get expense items that affect stock by warehouse
     */
    public Map<String, Object> getStockEffectItemsByWarehouse(Long warehouseId) {
        try {
            ValidationService.validate(warehouseId, "Warehouse ID");

            List<ExpenseItem> expenseItems = expenseItemRepository.findStockEffectItemsByWarehouse(warehouseId);

            return ResponseMapper.buildResponse(Responses.SUCCESS, expenseItems);

        } catch (IllegalArgumentException e) {
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }

    // ====================== VALIDATION METHODS ======================

    private void validateExpenseItemRequest(ExpenseItemRequestDTO request) {
        ValidationService.validate(request.getExpenseId(), "Expense ID");

        if (request.getExpenseItems() == null || request.getExpenseItems().isEmpty()) {
            throw new IllegalArgumentException("Expense items list cannot be null or empty");
        }

        for (ExpenseItemRequestDTO.ExpenseItemDTO item : request.getExpenseItems()) {
            ValidationService.validate(item.getItemId(), "Item ID");
            ValidationService.validate(item.getUnitId(), "Unit ID");
            ValidationService.validate(item.getQuantity(), "Quantity");
            ValidationService.validate(item.getRate(), "Rate");
            ValidationService.validate(item.getAmount(), "Amount");
            ValidationService.validate(item.getStockEffect(), "Stock effect flag");

            if (item.getQuantity().compareTo(BigDecimal.ZERO) <= 0) {
                throw new IllegalArgumentException("Quantity must be greater than zero");
            }
            if (item.getRate().compareTo(BigDecimal.ZERO) < 0) {
                throw new IllegalArgumentException("Rate cannot be negative");
            }
            if (item.getAmount().compareTo(BigDecimal.ZERO) < 0) {
                throw new IllegalArgumentException("Amount cannot be negative");
            }

            // If stockEffect is true, warehouseId must be provided
            if (item.getStockEffect() && item.getWarehouseId() == null) {
                throw new IllegalArgumentException("Warehouse ID is required when stock effect is true");
            }
        }
    }
}
