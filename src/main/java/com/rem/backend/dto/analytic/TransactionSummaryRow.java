package com.rem.backend.dto.analytic;

import java.time.LocalDateTime;

public record TransactionSummaryRow(
        String accountName,
        String transactionType,
        double amount,
        String comments,
        String projectName,
        String customerName,
        String unitSerialNo,
        String createdBy,
        String updatedBy,
        LocalDateTime createdDate,
        LocalDateTime updatedDate,
        Long organizationAccountId,
        Long vendorAccountId,
        String vendorAccountName,
        String direction,
        String accountTransactionType,
        String source,
        long sourceId
) {
}
