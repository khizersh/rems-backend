package com.rem.backend.accountmanagement.service;

import com.rem.backend.dto.analytic.DateRangeRequest;
import com.rem.backend.dto.analytic.TransactionSummaryRow;
import com.rem.backend.dto.orgAccount.TransferFundRequest;
import com.rem.backend.accountmanagement.entity.OrganizationAccount;
import com.rem.backend.accountmanagement.entity.OrganizationAccountDetail;
import com.rem.backend.entity.project.Project;
import com.rem.backend.enums.TransactionType;
import com.rem.backend.repository.OrganizationAccountDetailRepo;
import com.rem.backend.repository.OrganizationAccoutRepo;
import com.rem.backend.repository.ProjectRepo;
import com.rem.backend.repository.TransactionSummaryRepository;
import com.rem.backend.utility.ResponseMapper;
import com.rem.backend.utility.Responses;
import com.rem.backend.utility.Utility;
import com.rem.backend.utility.ValidationService;
import jakarta.transaction.Transactional;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.interceptor.TransactionAspectSupport;

import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.Optional;

@Service
@AllArgsConstructor
@Slf4j
public class OrganizationAccountService {

    private final OrganizationAccoutRepo organizationAccountRepo;
    private final OrganizationAccountDetailRepo organizationAccountDetailRepo;
    private final ProjectRepo projectRepo;
    private final TransactionSummaryRepository transactionSummaryRepository;

    public Map<String, Object> getOrgAccountsByOrgId(long orgId) {
        try {
            ValidationService.validate(orgId, "orgId");
            List list = organizationAccountRepo.findByOrganizationId(orgId);
            return ResponseMapper.buildResponse(Responses.SUCCESS, list);

        } catch (IllegalArgumentException e) {
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }

    public Map<String, Object> getAccountDetailsByDateRangeAndByAccount(DateRangeRequest request, Pageable pageable) {
        try {
            SummaryFilter filter = validateSummaryFilter(request);
            Page<TransactionSummaryRow> rows = transactionSummaryRepository.findPage(
                    request.getOrganizationId(), filter.accountId(), request.getTransactionType(),
                    filter.start(), filter.end(), pageable);
            return ResponseMapper.buildResponse(Responses.SUCCESS, rows);
        } catch (IllegalArgumentException e) {
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            log.error("Failed to load transaction summary", e);
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }


    public Map<String, Object> getAccountDetailsByDateRangeAndByAccountWithoutPagination(DateRangeRequest request) {
        try {
            SummaryFilter filter = validateSummaryFilter(request);
            Sort sort = Sort.by("asc".equalsIgnoreCase(request.getSortDir())
                    ? Sort.Direction.ASC : Sort.Direction.DESC, request.getSortBy());
            List<TransactionSummaryRow> rows = transactionSummaryRepository.findAll(
                    request.getOrganizationId(), filter.accountId(), request.getTransactionType(),
                    filter.start(), filter.end(), sort);
            return ResponseMapper.buildResponse(Responses.SUCCESS, rows);
        } catch (IllegalArgumentException e) {
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            log.error("Failed to load transaction summary for print", e);
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }

    private SummaryFilter validateSummaryFilter(DateRangeRequest request) {
        ValidationService.validate(request, "request");
        if (request.getOrganizationId() <= 0) {
            throw new IllegalArgumentException("Organization id must be greater than zero");
        }
        ValidationService.validate(request.getTransactionType(), "Transaction type");
        if (request.getStartDate() == null || request.getStartDate().isBlank()
                || request.getEndDate() == null || request.getEndDate().isBlank()) {
            throw new IllegalArgumentException("Start date and end date are required");
        }
        LocalDateTime start;
        LocalDateTime end;
        try {
            start = Utility.getStartOfDay(request.getStartDate());
            end = Utility.getStartOfDay(request.getEndDate()).plusDays(1);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("Dates must use the format d-M-yyyy", e);
        }
        if (!start.isBefore(end)) {
            throw new IllegalArgumentException("Start date cannot be after end date");
        }
        Long accountId = null;
        String filteredBy = request.getFilteredBy();
        boolean accountSelected = filteredBy == null || filteredBy.isBlank()
                ? request.getFilteredId() != 0
                : !filteredBy.equalsIgnoreCase("all");
        if (accountSelected) {
            if (request.getFilteredId() <= 0) {
                throw new IllegalArgumentException("Account id must be greater than zero");
            }
            accountId = request.getFilteredId();
        }
        return new SummaryFilter(accountId, start, end);
    }

    private record SummaryFilter(Long accountId, LocalDateTime start, LocalDateTime end) {
    }


    public Map<String, Object> getOrgAccountsById(long acctId) {
        try {
            ValidationService.validate(acctId, "account");
            Optional<OrganizationAccount> organizationAccountOptional = organizationAccountRepo.findById(acctId);

            if (organizationAccountOptional.isEmpty())
                throw new IllegalArgumentException("Invalid Account");


            return ResponseMapper.buildResponse(Responses.SUCCESS, organizationAccountOptional.get());

        } catch (IllegalArgumentException e) {
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }


    public Map<String, Object> getOrgAccountDetailByOrgAcctId(long orgAcctId, Pageable pageable) {
        try {
            ValidationService.validate(orgAcctId, "orgId");
            Page<OrganizationAccountDetail> accountDetails = organizationAccountDetailRepo.findByOrganizationAcctId(orgAcctId, pageable);
            return ResponseMapper.buildResponse(Responses.SUCCESS, accountDetails);

        } catch (IllegalArgumentException e) {
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }


    public Map<String, Object> getOrgAccountDetailByOrgAcctIdWithoutPagination(long orgAcctId) {
        Map<String, Object> response = new HashMap<>();

        try {
            ValidationService.validate(orgAcctId, "orgId");
            Optional<OrganizationAccount> organizationAccountOptional = organizationAccountRepo.findById(orgAcctId);

            if (organizationAccountOptional.isEmpty())
                throw new IllegalArgumentException("Invalid Account");

            OrganizationAccount account = organizationAccountOptional.get();


            List<OrganizationAccountDetail> accountDetails = organizationAccountDetailRepo.findByOrganizationAcctIdOrderByIdDesc(orgAcctId);

            response.put("account", account);
            response.put("list", accountDetails);

            return ResponseMapper.buildResponse(Responses.SUCCESS, response);

        } catch (IllegalArgumentException e) {
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }

    public Map<String, Object> addAccountByOrg(OrganizationAccount organizationAccount, String loggedInUser) {
        try {
            ValidationService.validate(loggedInUser, "loggedInUser");
            ValidationService.validate(organizationAccount.getAccountNo(), "orgId");
            ValidationService.validate(organizationAccount.getOrganizationId(), "orgId");
            ValidationService.validate(organizationAccount.getBankName(), "orgId");
            organizationAccount.setCreatedBy(loggedInUser);
            organizationAccount.setUpdatedBy(loggedInUser);
            return ResponseMapper.buildResponse(Responses.SUCCESS, organizationAccountRepo.save(organizationAccount));

        } catch (IllegalArgumentException e) {
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }


    public Map<String, Object> addOrgAcctDetail(OrganizationAccountDetail organizationAccountDetail, String loggedInUser) {
        try {
            ValidationService.validate(loggedInUser, "loggedInUser");
            ValidationService.validate(organizationAccountDetail.getOrganizationAcctId(), "organization account");
            ValidationService.validate(organizationAccountDetail.getCustomerAccountId(), "customer account");
            ValidationService.validate(organizationAccountDetail.getCustomerPaymentDetailId(), "customer payment");
            ValidationService.validate(organizationAccountDetail.getAmount(), "orgId");

            Optional<OrganizationAccount> organizationAccountOptional = organizationAccountRepo.findById(organizationAccountDetail.getOrganizationAcctId());
            if (!organizationAccountOptional.isPresent())
                return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, "Invalid Account");


            OrganizationAccount organizationAccount = organizationAccountOptional.get();
            organizationAccount.setTotalAmount(organizationAccount.getTotalAmount() + organizationAccountDetail.getAmount());

            organizationAccountDetail.setTransactionType(TransactionType.DEBIT);
            organizationAccountDetail.setCreatedBy(loggedInUser);
            organizationAccountDetail.setUpdatedBy(loggedInUser);
            organizationAccountRepo.save(organizationAccount);
            return ResponseMapper.buildResponse(Responses.SUCCESS, organizationAccountDetailRepo.save(organizationAccountDetail));

        } catch (IllegalArgumentException e) {
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }


    @Transactional
    public Map<String, Object> transferFund(TransferFundRequest transferFundRequest, String loggedInUser) {
        String idempotencyKey = normalizeIdempotencyKey(transferFundRequest.getIdempotencyKey());
        try {
            ValidationService.validate(loggedInUser, "loggedInUser");
            ValidationService.validate(transferFundRequest.getFromAccountId(), "From Account");
            ValidationService.validate(transferFundRequest.getToAccountId(), "To Account");
            ValidationService.validate(transferFundRequest.getAmount(), "Amount");

            if (idempotencyKey != null) {
                Optional<OrganizationAccountDetail> existingOpt =
                        organizationAccountDetailRepo.findByIdempotencyKey(idempotencyKey);
                if (existingOpt.isPresent()) {
                    if (matchesIdempotentTransfer(existingOpt.get(), transferFundRequest)) {
                        return ResponseMapper.buildResponse(Responses.SUCCESS, "Successfully updated!");
                    }
                    throw new IllegalArgumentException(
                            "Idempotency key is already associated with a different transfer");
                }
            }

            Optional<OrganizationAccount> fromAcccountOpt = organizationAccountRepo.findById(transferFundRequest.getFromAccountId());
            if (fromAcccountOpt.isEmpty())
                throw new IllegalArgumentException("Invalid From Account");


            Optional<OrganizationAccount> toAcccountOpt = organizationAccountRepo.findById(transferFundRequest.getToAccountId());
            if (toAcccountOpt.isEmpty())
                throw new IllegalArgumentException("To From Account");

            OrganizationAccount fromAccount = fromAcccountOpt.get();
            OrganizationAccount toAccount = toAcccountOpt.get();



            fromAccount.setTotalAmount(fromAccount.getTotalAmount() - transferFundRequest.getAmount());
            toAccount.setTotalAmount(toAccount.getTotalAmount() + transferFundRequest.getAmount());

            OrganizationAccountDetail fromAccountDetail = new OrganizationAccountDetail();
            fromAccountDetail.setOrganizationAcctId(fromAccount.getId());
            fromAccountDetail.setAmount(transferFundRequest.getAmount());
            fromAccountDetail.setComments("Internal fund transfer from account " + "\"" + fromAccount.getName() + "\"" + " to account " + "\"" + toAccount.getName() + "\"");
            fromAccountDetail.setTransactionType(TransactionType.CREDIT);
            fromAccountDetail.setCreatedBy(loggedInUser);
            fromAccountDetail.setUpdatedBy(loggedInUser);
            fromAccountDetail.setIdempotencyKey(idempotencyKey);
            organizationAccountDetailRepo.save(fromAccountDetail);


            OrganizationAccountDetail toAccountDetail = new OrganizationAccountDetail();
            toAccountDetail.setOrganizationAcctId(toAccount.getId());
            toAccountDetail.setAmount(transferFundRequest.getAmount());
            toAccountDetail.setComments("Internal fund transfer from account " + "\"" + fromAccount.getName() + "\"" + " to account " + "\"" + toAccount.getName() + "\"");
            toAccountDetail.setTransactionType(TransactionType.DEBIT);
            toAccountDetail.setCreatedBy(loggedInUser);
            toAccountDetail.setUpdatedBy(loggedInUser);
            organizationAccountDetailRepo.save(toAccountDetail);

            organizationAccountRepo.save(fromAccount);
            organizationAccountRepo.save(toAccount);
            return ResponseMapper.buildResponse(Responses.SUCCESS, "Successfully updated!");

        } catch (IllegalArgumentException e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (DataIntegrityViolationException e) {
            if (idempotencyKey != null) {
                Optional<OrganizationAccountDetail> replay =
                        organizationAccountDetailRepo.findByIdempotencyKey(idempotencyKey);
                if (replay.isPresent() && matchesIdempotentTransfer(replay.get(), transferFundRequest)) {
                    TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
                    return ResponseMapper.buildResponse(Responses.SUCCESS, "Successfully updated!");
                }
            }
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        } catch (Exception e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }

    }

    private static String normalizeIdempotencyKey(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static boolean matchesIdempotentTransfer(
            OrganizationAccountDetail existing, TransferFundRequest transferFundRequest) {
        return existing.getOrganizationAcctId() == transferFundRequest.getFromAccountId()
                && Double.compare(existing.getAmount(), transferFundRequest.getAmount()) == 0;
    }


    public OrganizationAccount deductFromOrgAcct(OrganizationAccountDetail organizationAccountDetail, String loggedInUser) {
        try {
            ValidationService.validate(loggedInUser, "loggedInUser");
            ValidationService.validate(organizationAccountDetail.getOrganizationAcctId(), "organization account");
            ValidationService.validate(organizationAccountDetail.getAmount(), "orgId");

            Optional<Project> projectOptional = projectRepo.findByProjectIdAndIsActiveTrue(organizationAccountDetail.getProjectId());

            if (projectOptional.isPresent())
                organizationAccountDetail.setProjectName(projectOptional.get().getName());


            organizationAccountDetail.setCreatedBy(loggedInUser);
            organizationAccountDetail.setUpdatedBy(loggedInUser);
            organizationAccountDetail.setTransactionType(TransactionType.CREDIT);
            Optional<OrganizationAccount> organizationAccountOptional = organizationAccountRepo.findById(organizationAccountDetail.getOrganizationAcctId());

            if (!organizationAccountOptional.isPresent())
                throw new IllegalArgumentException("Invalid Account");


            OrganizationAccount organizationAccount = organizationAccountOptional.get();
            double remainingAmount = organizationAccount.getTotalAmount() - organizationAccountDetail.getAmount();

            if (remainingAmount < 0)
                throw new IllegalArgumentException("Not Enough Funds for this account " + organizationAccount.getAccountNo());


            organizationAccount.setTotalAmount(organizationAccount.getTotalAmount() - organizationAccountDetail.getAmount());
            organizationAccount.setUpdatedBy(loggedInUser);
            organizationAccountRepo.save(organizationAccount);
            organizationAccountDetailRepo.save(organizationAccountDetail);

            return organizationAccountOptional.get();

        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw e;
        }
    }



    @Transactional
    public Map<String , Object> addOrDeductBalance(OrganizationAccountDetail request, long organizationId , String loggedInUser) {


        try{
            // ✅ 1. Validate mandatory fields
            if (request.getOrganizationAcctId() <= 0) {
                throw new IllegalArgumentException("Organization account id is required");
            }

            if (request.getTransactionType() == null) {
                throw new IllegalArgumentException("Transaction type (CREDIT/DEBIT) is required");
            }

            if (request.getAmount() <= 0) {
                throw new IllegalArgumentException("Amount must be greater than zero");
            }

            if (request.getComments() == null || request.getComments().trim().isEmpty()) {
                throw new IllegalArgumentException("Comments are required");
            }

            if (request.getTransactionCategory() == null ) {
                throw new IllegalArgumentException("Comments are required");
            }



            // ✅ 2. Fetch organization account
            OrganizationAccount account = organizationAccountRepo
                    .findByIdAndOrganizationId(request.getOrganizationAcctId(), organizationId)
                    .orElseThrow(() -> new IllegalArgumentException("Organization account not found"));


            if (request.getProjectId() != 0){
               Project project =  projectRepo.findById(request.getProjectId())
                       .orElseThrow(() -> new IllegalArgumentException("Invalid Project Selected"));

               request.setProjectName(project.getName());
            }

            double currentBalance = account.getTotalAmount();
            double amount = request.getAmount();
            double newBalance;

            // ✅ 3. Apply CREDIT / DEBIT logic
            if (request.getTransactionType() == TransactionType.DEBIT) {
                newBalance = currentBalance + amount;
            }
            else if (request.getTransactionType() == TransactionType.CREDIT) {
                if (currentBalance < amount) {
                    throw new IllegalArgumentException("Insufficient balance");
                }
                newBalance = currentBalance - amount;
            }
            else {
                throw new IllegalArgumentException("Invalid transaction type");
            }

            // ✅ 4. Update account balance
            account.setTotalAmount(newBalance);
            account.setUpdatedBy(loggedInUser);
            organizationAccountRepo.save(account);

            // ✅ 5. Save account detail entry
            request.setUpdatedBy(loggedInUser);
            request.setCreatedBy(loggedInUser);
            OrganizationAccountDetail savedDetail = organizationAccountDetailRepo.save(request);

            return ResponseMapper.buildResponse(Responses.SUCCESS ,savedDetail);
        }catch (IllegalArgumentException e){
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER , e.getMessage());
        }catch (Exception e){
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE , e.getMessage());
        }

    }
}
