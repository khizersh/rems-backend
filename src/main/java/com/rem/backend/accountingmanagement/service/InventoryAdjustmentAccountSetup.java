package com.rem.backend.accountingmanagement.service;

import com.rem.backend.accountingmanagement.entity.AccountCategory;
import com.rem.backend.accountingmanagement.entity.AccountGroup;
import com.rem.backend.accountingmanagement.entity.AccountType;
import com.rem.backend.accountingmanagement.entity.ChartOfAccount;
import com.rem.backend.accountingmanagement.repos.AccountCategoryRepository;
import com.rem.backend.accountingmanagement.repos.AccountGroupRepository;
import com.rem.backend.accountingmanagement.repos.AccountTypeRepository;
import com.rem.backend.accountingmanagement.repos.ChartOfAccountRepository;
import com.rem.backend.accountingmanagement.utility.JournalUtilities;
import com.rem.backend.enums.AccountStatus;
import com.rem.backend.organizationmanagement.entity.Organization;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class InventoryAdjustmentAccountSetup {
    private final AccountTypeRepository typeRepository;
    private final AccountCategoryRepository categoryRepository;
    private final AccountGroupRepository groupRepository;
    private final ChartOfAccountRepository accountRepository;

    @Transactional(propagation = Propagation.MANDATORY)
    public void createForNewOrganization(Organization organization) {
        createAccount(organization, "INCOME", "OTHER INCOME", "Inventory Adjustment Gain",
                JournalUtilities.INVENTORY_ADJUSTMENT_GAIN);
        createAccount(organization, "EXPENSE", "INDIRECT EXPENSE", "Inventory Adjustment Loss",
                JournalUtilities.INVENTORY_ADJUSTMENT_LOSS);
        createAccount(organization, "EQUITY", "OPENING BALANCE ADJUSTMENTS",
                "Historical Customer Refund Adjustment",
                JournalUtilities.HISTORICAL_CUSTOMER_REFUND_ADJUSTMENT);
    }

    private void createAccount(Organization organization, String typeName, String categoryName,
                               String groupName, String code) {
        AccountType type = typeRepository.findByNameIgnoreCase(typeName)
                .orElseThrow(() -> new IllegalStateException("Account type not configured: " + typeName));
        AccountCategory category = new AccountCategory();
        category.setName(categoryName);
        category.setAccountType(type);
        category.setOrganization(organization);
        category = categoryRepository.save(category);

        AccountGroup group = new AccountGroup();
        group.setName(groupName);
        group.setAccountCategory(category);
        group.setOrganization(organization);
        group = groupRepository.save(group);

        ChartOfAccount account = new ChartOfAccount();
        account.setCode(code);
        account.setName(groupName);
        account.setOrganization(organization);
        account.setAccountGroup(group);
        account.setStatus(AccountStatus.ACTIVE);
        account.setSystemGenerated(true);
        accountRepository.save(account);
    }
}
