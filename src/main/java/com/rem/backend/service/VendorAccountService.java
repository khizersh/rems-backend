package com.rem.backend.service;

import com.rem.backend.entity.expense.Expense;
import com.rem.backend.entity.expense.ExpenseDetail;
import com.rem.backend.accountmanagement.entity.OrganizationAccount;
import com.rem.backend.accountmanagement.entity.OrganizationAccountDetail;
import com.rem.backend.entity.organization.Organization;
import com.rem.backend.entity.pdc.PdcRecord;
import com.rem.backend.entity.vendor.VendorAccount;
import com.rem.backend.entity.vendor.VendorPayment;
import com.rem.backend.enums.*;
import com.rem.backend.repository.*;
import com.rem.backend.utility.ResponseMapper;
import com.rem.backend.utility.Responses;
import com.rem.backend.utility.ValidationService;
import jakarta.transaction.Transactional;
import lombok.AllArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.interceptor.TransactionAspectSupport;

import java.time.LocalDate;
import java.util.*;

import static com.rem.backend.utility.Utility.getPaymentStatus;

@Service
@AllArgsConstructor
public class VendorAccountService {

    private final VendorAccountRepo vendorAccountRepository;
    private final OrganizationRepo organizationRepo;
    private final VendorAccountDetailRepo vendorAccountDetailRepo;
    private final OrganizationAccoutRepo organizationAccoutRepo;
    private final OrganizationAccountDetailRepo organizationAccountDetailRepo;
    private final ExpenseRepo expenseRepo;
    private final ExpenseDetailRepo expenseDetailRepo;
    private final PdcRecordRepo pdcRecordRepo;


    public Map<String, Object> getAllVendorAccounts(long orgId, Pageable pageable) {
        try {
            Page<VendorAccount> vendorAccounts = vendorAccountRepository.findAllByOrganizationId(orgId, pageable);
            return ResponseMapper.buildResponse(Responses.SUCCESS, vendorAccounts);
        } catch (Exception e) {
            e.printStackTrace();
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }


    @Transactional
    public Map<String, Object> paybackCredit(VendorPayment request, String loggedInUser) {
        try {

            ValidationService.validate(loggedInUser, "loggedInUser");
            ValidationService.validate(request.getVendorAccountId(), "vendor");
            ValidationService.validate(request.getAmountPaid(), "amount");
            ValidationService.validate(request.getOrganizationAccountId(), "organization account");
            ValidationService.validate(request.getOrganizationId(), "organization");

            VendorAccount account = vendorAccountRepository.findByIdForUpdate(request.getVendorAccountId())
                    .orElseThrow(() -> new IllegalArgumentException("Invalid Vendor"));


            Organization organization = organizationRepo.findById(request.getOrganizationId())
                    .orElseThrow(() -> new IllegalArgumentException("Invalid Organization"));

            if (!organization.isPaybackByVendor()){
                throw new IllegalArgumentException("Your organization does not support this");
            }

            if (account.getOrganizationId() != request.getOrganizationId()) {
                throw new IllegalArgumentException("Vendor does not belong to the organization");
            }

            if (!Double.isFinite(request.getAmountPaid()) || request.getAmountPaid() <= 0) {
                throw new IllegalArgumentException("Amount must be greater than zero");
            }
            if (request.getIdempotencyKey() != null && !request.getIdempotencyKey().isBlank()) {
                Optional<VendorPayment> existingTxn =
                        vendorAccountDetailRepo.findByIdempotencyKey(request.getIdempotencyKey());
                if (existingTxn.isPresent()) {
                    VendorPayment existing = existingTxn.get();
                    if (existing.getVendorAccountId() != request.getVendorAccountId()
                            || Double.compare(existing.getAmountPaid(), request.getAmountPaid()) != 0
                            || !Objects.equals(existing.getOrganizationAccountId(), request.getOrganizationAccountId())
                            || existing.getPaymentMethodType() != request.getPaymentMethodType()) {
                        throw new IllegalArgumentException("Idempotency key belongs to a different payment");
                    }
                    return ResponseMapper.buildResponse(Responses.SUCCESS, existing);
                }
            }
            if (account.getTotalCreditAmount() < request.getAmountPaid()) {
                throw new IllegalArgumentException("Amount cannot exceed vendor credit");
            }

            // ============================================================================
            // 🔹 PDC Flow: If payment type is CHEQUE, create PDC record ONLY
            // ============================================================================
            if (request.getPaymentMethodType() == PaymentType.CHEQUE) {
                // Validate cheque-specific fields
                ValidationService.validate(request.getPaymentDocNo(), "cheque number");
                if (request.getOrganizationAccountId() <= 0) {
                    throw new IllegalArgumentException("Organization account is required for a cheque");
                }
                OrganizationAccount chequeAccount = organizationAccoutRepo.findById(request.getOrganizationAccountId())
                        .orElseThrow(() -> new IllegalArgumentException("Organization account not found"));
                if (chequeAccount.getOrganizationId() != account.getOrganizationId()) {
                    throw new IllegalArgumentException("Organization account does not belong to the vendor organization");
                }

                LocalDate chequeDate = (request.getPaymentDocDate() != null)
                        ? request.getPaymentDocDate().toLocalDate()
                        : LocalDate.now();

                // Additional PDC validations
                if (chequeDate.isBefore(LocalDate.now())) {
                    throw new IllegalArgumentException("Cheque date must be today or a future date");
                }

                // Check for duplicate cheque number
                Optional<PdcRecord> existingPdc = pdcRecordRepo.findByChequeNumberAndOrganizationId(
                        request.getPaymentDocNo(), request.getOrganizationId());

                if (existingPdc.isPresent() && existingPdc.get().getStatus() == PdcStatus.PENDING) {
                    throw new IllegalArgumentException("A PDC with cheque number '" + request.getPaymentDocNo() + "' already exists");
                }

                // Create PDC Record ONLY
                PdcRecord pdcRecord = new PdcRecord();
                pdcRecord.setOrganizationId(request.getOrganizationId());
                pdcRecord.setVendorAccountId(account.getId());
                pdcRecord.setOrganizationAccountId(request.getOrganizationAccountId());
                pdcRecord.setAmount(request.getAmountPaid());
                pdcRecord.setPaidAmount(0.0); // Not paid yet
                pdcRecord.setChequeNumber(request.getPaymentDocNo());
                pdcRecord.setChequeDate(chequeDate);
                pdcRecord.setBankName(request.getComments() != null ? request.getComments() : "");
                pdcRecord.setStatus(PdcStatus.PENDING);
                pdcRecord.setTitle("Vendor Payback - " + account.getName() + " - Cheque #" + request.getPaymentDocNo());
                pdcRecord.setComments("PDC created for vendor credit payback to " + account.getName());
                pdcRecord.setCreatedBy(loggedInUser);
                pdcRecord.setUpdatedBy(loggedInUser);

                pdcRecord = pdcRecordRepo.save(pdcRecord);

                // ✅ Do NOT deduct from organization account for PDC
                // ✅ Do NOT reduce vendor credit immediately
                // ✅ Do NOT create VendorPayment entry - let PDC payment screen handle this

                Map<String, Object> responseData = new HashMap<>();
                responseData.put("pdcRecord", pdcRecord);
                responseData.put("message", "PDC created successfully. Payment will be processed when cheque is cleared.");

                return ResponseMapper.buildResponse(Responses.SUCCESS, responseData);
            }

            // ============================================================================
            // 🔹 Normal Flow: CASH/ONLINE/PAY_ORDER - Immediate payment
            // ============================================================================

            // If an organization account is supplied, deduct the amount from it and create an account detail
            Long orgAcctId = request.getOrganizationAccountId();
            if (orgAcctId != null && orgAcctId != 0) {
                OrganizationAccount orgAcct = organizationAccoutRepo.findById(orgAcctId)
                        .orElseThrow(() -> new IllegalArgumentException("Organization account not found"));

                if (orgAcct.getOrganizationId() != account.getOrganizationId()) {
                    throw new IllegalArgumentException("Organization account does not belong to the vendor organization");
                }
                double available = orgAcct.getTotalAmount();
                if (available < request.getAmountPaid()) {
                    throw new IllegalArgumentException("Insufficient funds in the organization account");
                }

                orgAcct.setTotalAmount(available - request.getAmountPaid());
                orgAcct.setUpdatedBy(loggedInUser);
                organizationAccoutRepo.save(orgAcct);

                OrganizationAccountDetail detail = new OrganizationAccountDetail();
                detail.setOrganizationAcctId(orgAcct.getId());
                detail.setAmount(request.getAmountPaid());
                detail.setComments("Vendor payback to " + account.getName());
                detail.setTransactionType(TransactionType.CREDIT); // deducted from org account
                detail.setCreatedBy(loggedInUser);
                detail.setUpdatedBy(loggedInUser);
                if (request.getCreatedDate() != null) {
                    detail.setCreatedDate(request.getCreatedDate());
                }
                organizationAccountDetailRepo.save(detail);
            }

            double updatedCreditBalance = account.getTotalCreditAmount() - request.getAmountPaid();
            account.setTotalCreditAmount(updatedCreditBalance);
            account.setTotalAmountPaid(account.getTotalAmountPaid() + request.getAmountPaid());
            account.setUpdatedBy(loggedInUser);
            vendorAccountRepository.save(account);

            VendorPayment vendorPayment = new VendorPayment();
            vendorPayment.setAmountPaid(request.getAmountPaid());
            vendorPayment.setOrganizationAccountId(request.getOrganizationAccountId());
            vendorPayment.setCreditAmount(0);
            vendorPayment.setBalanceAmount(updatedCreditBalance);
            vendorPayment.setVendorPaymentType(VendorPaymentType.DUE_CLEARANCE);
            vendorPayment.setTransactionType(TransactionType.DEBIT);
            vendorPayment.setVendorAccountId(account.getId());
            vendorPayment.setPaymentMethodType(request.getPaymentMethodType());
            vendorPayment.setUpdatedBy(loggedInUser);
            vendorPayment.setCreatedBy(loggedInUser);
            vendorPayment.setComments(request.getComments());
            vendorPayment.setIdempotencyKey(request.getIdempotencyKey() == null || request.getIdempotencyKey().isBlank()
                    ? null : request.getIdempotencyKey());
            if (request.getCreatedDate() != null) {
                vendorPayment.setCreatedDate(request.getCreatedDate());
            }

            vendorAccountDetailRepo.save(vendorPayment);



            return ResponseMapper.buildResponse(Responses.SUCCESS, account);
        } catch (IllegalArgumentException e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            e.printStackTrace();
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            e.printStackTrace();
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }

    // New: update an existing payback (DUE_CLEARANCE) payment. Handles increased/decreased amounts
    // and organization account changes (refund old, deduct new). Keeps transactional safety.
    @Transactional
    public Map<String, Object> updatePaybackCredit(Long paymentId, VendorPayment request, String loggedInUser) {
        try {
            ValidationService.validate(loggedInUser, "loggedInUser");
            ValidationService.validate(paymentId, "paymentId");
            ValidationService.validate(request.getAmountPaid(), "amount");
            ValidationService.validate(request.getOrganizationAccountId(), "organization account");
            ValidationService.validate(request.getOrganizationId(), "organization");

            Long vendorId = vendorAccountDetailRepo.findVendorAccountIdById(paymentId)
                    .orElseThrow(() -> new IllegalArgumentException("Payback payment not found"));
            VendorAccount vendorAccount = vendorAccountRepository.findByIdForUpdate(vendorId)
                    .orElseThrow(() -> new IllegalArgumentException("Vendor account not found"));
            VendorPayment existing = vendorAccountDetailRepo.findByIdForUpdate(paymentId)
                    .orElseThrow(() -> new IllegalArgumentException("Payback payment not found"));
            if (existing.getVendorAccountId() != vendorId) {
                throw new IllegalArgumentException("Payment vendor changed; retry the update");
            }

            if (!VendorPaymentType.DUE_CLEARANCE.equals(existing.getVendorPaymentType())) {
                throw new IllegalArgumentException("Only DUE_CLEARANCE payments can be updated via this API");
            }
            if (existing.getExpenseId() != 0) {
                throw new IllegalArgumentException("Expense or PDC payments cannot be updated as standalone paybacks");
            }

            // validate organization
            Organization organization = organizationRepo.findById(request.getOrganizationId())
                    .orElseThrow(() -> new IllegalArgumentException("Invalid Organization"));
            if (!organization.isPaybackByVendor()) {
                throw new IllegalArgumentException("Your organization does not support this");
            }
            if (vendorAccount.getOrganizationId() != request.getOrganizationId()) {
                throw new IllegalArgumentException("Vendor does not belong to the organization");
            }

            // primitives: amountPaid is a double (primitive) so cannot be null - use direct values
            double oldAmount = existing.getAmountPaid();
            double newAmount = request.getAmountPaid();
            if (!Double.isFinite(newAmount) || newAmount <= 0) {
                throw new IllegalArgumentException("Amount must be greater than zero");
            }
            double delta = newAmount - oldAmount; // positive => more deducted from org; negative => refund to org

            Long oldOrgAcctId = existing.getOrganizationAccountId();
            Long newOrgAcctId = request.getOrganizationAccountId();

            OrganizationAccount oldOrgAcct = null;
            OrganizationAccount newOrgAcct = null;

            if (oldOrgAcctId != null && oldOrgAcctId != 0) {
                oldOrgAcct = organizationAccoutRepo.findById(oldOrgAcctId)
                        .orElseThrow(() -> new IllegalArgumentException("Old organization account not found"));
            }
            if (newOrgAcctId != null && newOrgAcctId != 0) {
                newOrgAcct = organizationAccoutRepo.findById(newOrgAcctId)
                        .orElseThrow(() -> new IllegalArgumentException("New organization account not found"));
                if (newOrgAcct.getOrganizationId() != vendorAccount.getOrganizationId()) {
                    throw new IllegalArgumentException("Organization account does not belong to the vendor organization");
                }
            }

            // if org account changed: refund old full amount and deduct new full amount
            if (!Objects.equals(oldOrgAcctId == null || oldOrgAcctId == 0 ? null : oldOrgAcctId,
                    newOrgAcctId == null || newOrgAcctId == 0 ? null : newOrgAcctId)) {
                if (oldOrgAcct != null) {
                    double refunded = oldAmount;
                    double cur = oldOrgAcct.getTotalAmount();
                    oldOrgAcct.setTotalAmount((cur) + refunded);
                    oldOrgAcct.setUpdatedBy(loggedInUser);
                    organizationAccoutRepo.save(oldOrgAcct);

                    OrganizationAccountDetail refundDetail = new OrganizationAccountDetail();
                    refundDetail.setOrganizationAcctId(oldOrgAcct.getId());
                    refundDetail.setAmount(refunded);
                    refundDetail.setComments("Refund from organization account for payment update (vendor: " + vendorAccount.getName() + ")");
                    refundDetail.setTransactionType(TransactionType.DEBIT); // money added to old account
                    refundDetail.setCreatedBy(loggedInUser);
                    refundDetail.setUpdatedBy(loggedInUser);
                    organizationAccountDetailRepo.save(refundDetail);
                }

                if (newOrgAcct != null) {
                    double available = newOrgAcct.getTotalAmount();
                    if (available < newAmount) {
                        throw new IllegalArgumentException("Insufficient funds in the new organization account");
                    }
                    newOrgAcct.setTotalAmount(available - newAmount);
                    newOrgAcct.setUpdatedBy(loggedInUser);
                    organizationAccoutRepo.save(newOrgAcct);

                    OrganizationAccountDetail deductDetail = new OrganizationAccountDetail();
                    deductDetail.setOrganizationAcctId(newOrgAcct.getId());
                    deductDetail.setAmount(newAmount);
                    deductDetail.setComments("Deduct for vendor payback update (vendor: " + vendorAccount.getName() + ")");
                    deductDetail.setTransactionType(TransactionType.CREDIT);
                    deductDetail.setCreatedBy(loggedInUser);
                    deductDetail.setUpdatedBy(loggedInUser);
                    organizationAccountDetailRepo.save(deductDetail);
                }

            } else {
                // same org account (or both null/zero): apply delta on the single organization account
                OrganizationAccount target = newOrgAcct != null ? newOrgAcct : oldOrgAcct;
                if (target != null) {
                    double available = target.getTotalAmount();
                    if (delta > 0 && available < delta) {
                        throw new IllegalArgumentException("Insufficient funds in the organization account for increased amount");
                    }

                    // apply balance change
                    target.setTotalAmount(available - delta);
                    target.setUpdatedBy(loggedInUser);
                    organizationAccoutRepo.save(target);

                    // create account detail for delta
                    if (delta > 0) {
                        OrganizationAccountDetail deductDetail = new OrganizationAccountDetail();
                        deductDetail.setOrganizationAcctId(target.getId());
                        deductDetail.setAmount(delta);
                        deductDetail.setComments("Deduct for increased vendor payback (vendor: " + vendorAccount.getName() + ")");
                        deductDetail.setTransactionType(TransactionType.CREDIT);
                        deductDetail.setCreatedBy(loggedInUser);
                        deductDetail.setUpdatedBy(loggedInUser);
                        organizationAccountDetailRepo.save(deductDetail);
                    } else if (delta < 0) {
                        OrganizationAccountDetail refundDetail = new OrganizationAccountDetail();
                        refundDetail.setOrganizationAcctId(target.getId());
                        refundDetail.setAmount(-delta);
                        refundDetail.setComments("Refund for decreased vendor payback (vendor: " + vendorAccount.getName() + ")");
                        refundDetail.setTransactionType(TransactionType.DEBIT);
                        refundDetail.setCreatedBy(loggedInUser);
                        refundDetail.setUpdatedBy(loggedInUser);
                        organizationAccountDetailRepo.save(refundDetail);
                    }
                }
            }

            // adjust vendor account totals: vendorAccount currently reflects the old payment already,
            // so new total = current - delta
            double newVendorCredit = vendorAccount.getTotalCreditAmount() - delta;
            if (newVendorCredit < 0) {
                throw new IllegalArgumentException("Vendor credit cannot become negative");
            }
            if (vendorAccount.getTotalAmountPaid() + delta < 0) {
                throw new IllegalArgumentException("Vendor paid total is inconsistent; reconcile the account before updating this payment");
            }
            if (delta != 0) {
                for (VendorPayment payment : vendorAccountDetailRepo.findByVendorAccountIdOrderByIdAsc(vendorId)) {
                    if (payment.getId() >= existing.getId()) {
                        double updatedBalance = payment.getBalanceAmount() - delta;
                        if (!Double.isFinite(updatedBalance) || (delta > 0 && updatedBalance < -0.0000001)) {
                            throw new IllegalArgumentException("Vendor history cannot safely accommodate this payment change");
                        }
                        payment.setBalanceAmount(updatedBalance);
                        payment.setUpdatedBy(loggedInUser);
                        vendorAccountDetailRepo.save(payment);
                    }
                }
            }
            vendorAccount.setTotalCreditAmount(newVendorCredit);
            vendorAccount.setTotalAmountPaid(vendorAccount.getTotalAmountPaid() + delta);
            vendorAccount.setUpdatedBy(loggedInUser);
            vendorAccountRepository.save(vendorAccount);

            // update payment record
            existing.setAmountPaid(newAmount);
            existing.setOrganizationAccountId(newOrgAcctId);
            existing.setComments(request.getComments());
            existing.setUpdatedBy(loggedInUser);
            vendorAccountDetailRepo.save(existing);

            return ResponseMapper.buildResponse(Responses.SUCCESS, existing);
        } catch (IllegalArgumentException e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }

    public Map<String, Object> getAllVendorAccountsWithSearch(long orgId, String searchName, Pageable pageable) {
        try {
            Page<VendorAccount> vendorAccounts = vendorAccountRepository.findByOrganizationIdWithSearch(orgId, searchName, pageable);
            return ResponseMapper.buildResponse(Responses.SUCCESS, vendorAccounts);
        } catch (Exception e) {
            e.printStackTrace();
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }

    public Map<String, Object> getAllVendorAccountsByOrg(long orgId) {
        try {
            List<Map<String, Object>> vendorAccounts = vendorAccountRepository.findAllByOrgId(orgId);
            return ResponseMapper.buildResponse(Responses.SUCCESS, vendorAccounts);
        } catch (Exception e) {
            e.printStackTrace();
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }


    public Map<String, Object> getAccountById(long accountId) {
        try {
            Optional<VendorAccount> vendorAccounts = vendorAccountRepository.findById(accountId);
            if (vendorAccounts.isEmpty())
                throw new IllegalArgumentException("Invalid account!");

            return ResponseMapper.buildResponse(Responses.SUCCESS, vendorAccounts.get());
        } catch (IllegalArgumentException e) {
            e.printStackTrace();
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            e.printStackTrace();
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }

    public Map<String, Object> getVendorDetailsByAccount(long acctId, Pageable pageable) {
        try {

            Optional<VendorAccount> vendorAccountOptional = vendorAccountRepository.findById(acctId);
            if (vendorAccountOptional.isEmpty())
                throw new IllegalArgumentException("Invalid Vendor Account");


            Page<VendorPayment> vendorAccountDetail = vendorAccountDetailRepo.findByVendorAccountIdOrderByIdDesc(acctId, pageable);


            vendorAccountDetail.getContent().forEach(payment -> {

                        if (payment.getOrganizationAccountId() != null && payment.getOrganizationAccountId() != 0) {
                            Optional<OrganizationAccount> organizationAccountOptional = organizationAccoutRepo.findById(payment.getOrganizationAccountId());
                            payment.setOrganizationAccount(organizationAccountOptional.get().getName());
                        }

                        payment.setVendorAccount(vendorAccountOptional.get().getName());
                    }
            );

            return ResponseMapper.buildResponse(Responses.SUCCESS, vendorAccountDetail);
        } catch (Exception e) {
            e.printStackTrace();
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }


    public Map<String, Object> getVendorDetailsByAccountWithoutPagination(long acctId) {

        Map<String, Object> response = new HashMap<>();
        try {

            Optional<VendorAccount> accountOptional = vendorAccountRepository.findById(acctId);
            if (accountOptional.isEmpty())
                throw new IllegalArgumentException("Invalid Vendor Account");


            List<VendorPayment> vendorAccounts = vendorAccountDetailRepo.findByVendorAccountIdOrderByIdDesc(acctId);

            vendorAccounts.forEach(payment -> {
                        if (payment.getOrganizationAccountId() != null) {
                            Optional<OrganizationAccount> organizationAccountOptional = organizationAccoutRepo.findById(payment.getOrganizationAccountId());
                            organizationAccountOptional.ifPresent(organizationAccount -> payment.setOrganizationAccount(organizationAccount.getName()));
                        }
                        payment.setVendorAccount(accountOptional.get().getName());
                    }
            );

            VendorAccount account = accountOptional.get();

            response.put("list", vendorAccounts);
            response.put("totalPaid", account.getTotalAmountPaid());
            response.put("totalCredit", account.getTotalCreditAmount());
            response.put("totalAmount", account.getTotalAmount());


            return ResponseMapper.buildResponse(Responses.SUCCESS, response);
        } catch (Exception e) {
            e.printStackTrace();
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }

    // ✅ Get all vendor accounts by name or get all
    public Map<String, Object> getAllVendorAccountsFilter(String nameFilter) {
        try {
            List<VendorAccount> vendorAccounts;
            if (nameFilter != null && !nameFilter.isBlank()) {
                vendorAccounts = vendorAccountRepository.findByNameContainingIgnoreCase(nameFilter);
            } else {
                vendorAccounts = vendorAccountRepository.findAll();
            }
            return ResponseMapper.buildResponse(Responses.SUCCESS, vendorAccounts);
        } catch (Exception e) {
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }


    // ✅ Get all vendor accounts by name or get all
    public Map<String, Object> updatingBalanceAmount() {
        try {

            Optional<VendorAccount> optional = vendorAccountRepository.findById(57l);

            List<VendorPayment> vendorPayments =
                    vendorAccountDetailRepo.findByVendorAccountIdOrderByIdAsc(optional.get().getId());

            double paidAmount = 0, creditAmount = 0;
            vendorPayments.forEach(payment -> {


            });

            return ResponseMapper.buildResponse(Responses.SUCCESS, vendorPayments);
        } catch (Exception e) {
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }


    // ✅ Get all vendor accounts by name or get all
    public List<VendorPayment> getVendorPaymentsAsc(long vendorAccountId) {

        Optional<VendorAccount> optional =
                vendorAccountRepository.findById(vendorAccountId);

        if (optional.isEmpty()) {
            return Collections.emptyList();
        }

        List<VendorPayment> payments =
                vendorAccountDetailRepo
                        .findByVendorAccountIdOrderByIdAsc(optional.get().getId());

        double runningBalance = 0.0;

        for (VendorPayment vp : payments) {

            if (VendorPaymentType.DIRECT_PURCHASE.equals(vp.getVendorPaymentType())
                    || VendorPaymentType.PDC_CREATION.equals(vp.getVendorPaymentType())
                    || vp.getVendorPaymentType() == null) {
                runningBalance += vp.getCreditAmount();
            }

            if (VendorPaymentType.DUE_CLEARANCE.equals(vp.getVendorPaymentType())
                    || VendorPaymentType.PDC_CLEARANCE.equals(vp.getVendorPaymentType())) {
                runningBalance -= vp.getAmountPaid();
            }

            vp.setBalanceAmount(runningBalance);
        }

        return payments;
    }


    // ✅ Get a vendor account by ID
    public Map<String, Object> getVendorAccountById(long id) {
        try {
            ValidationService.validate(id, "vendorAccountId");
            Optional<VendorAccount> optional = vendorAccountRepository.findById(id);
            if (optional.isPresent()) {
                return ResponseMapper.buildResponse(Responses.SUCCESS, optional.get());
            } else {
                return ResponseMapper.buildResponse(Responses.NO_DATA_FOUND, "Vendor account not found");
            }
        } catch (IllegalArgumentException e) {
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }

    // ✅ Create a vendor account
    @Transactional
    public Map<String, Object> createVendorAccount(VendorAccount vendorAccount, String loggedInUser) {
        try {
            ValidationService.validate(loggedInUser, "loggedInUser");
            ValidationService.validate(vendorAccount.getName(), "name");
            ValidationService.validate(vendorAccount.getOrganizationId(), "organization");
            validateOpeningAmounts(vendorAccount);

            vendorAccount.setCreatedBy(loggedInUser);
            vendorAccount.setUpdatedBy(loggedInUser);

            vendorAccount = vendorAccountRepository.save(vendorAccount);

            VendorPayment payment = new VendorPayment();

            payment.setVendorAccountId(vendorAccount.getId());
            payment.setUpdatedBy(loggedInUser);
            payment.setCreatedBy(loggedInUser);
            payment.setVendorAccount(vendorAccount.getName());
            payment.setCreditAmount(vendorAccount.getTotalCreditAmount());
            payment.setBalanceAmount(vendorAccount.getTotalCreditAmount());
            payment.setAmountPaid(vendorAccount.getTotalAmountPaid());
            payment.setVendorPaymentType(VendorPaymentType.DIRECT_PURCHASE);
            if (vendorAccount.getTotalAmountPaid() == vendorAccount.getTotalAmount())
                payment.setTransactionType(TransactionType.DEBIT);
            else if (vendorAccount.getTotalCreditAmount() == vendorAccount.getTotalAmount())
                payment.setTransactionType(TransactionType.CREDIT);
            else payment.setTransactionType(TransactionType.DEBIT_CREDIT);
            vendorAccountDetailRepo.save(payment);


            Expense expense = new Expense();
            expense.setVendorAccountId(vendorAccount.getId());
            expense.setOrganizationId(vendorAccount.getOrganizationId());
            expense.setVendorName(vendorAccount.getName());
            expense.setComments("Historical expense added during system onboarding");
            expense.setExpenseTitle("Historical expense added during system onboarding");
            expense.setExpenseType(ExpenseType.HISTORICAL);
            expense.setExpenseTypeId(0l);
            expense.setOrganizationAccountId(0l);
            expense.setProjectId(0l);
            expense.setCreditAmount(vendorAccount.getTotalCreditAmount());
            expense.setAmountPaid(vendorAccount.getTotalAmountPaid());
            expense.setTotalAmount(vendorAccount.getTotalCreditAmount() + vendorAccount.getTotalAmountPaid());
            expense.setCreatedBy(loggedInUser);
            expense.setUpdatedBy(loggedInUser);
            expense.setPaymentStatus(getPaymentStatus(expense));

            expense = expenseRepo.save(expense);

            vendorAccount.setHistoryExpenseId(expense.getId());
            vendorAccountRepository.save(vendorAccount);

            ExpenseDetail expenseDetail = new ExpenseDetail();
            expenseDetail.setExpenseTitle(expense.getExpenseTitle());
            expenseDetail.setExpenseId(expense.getId());
            expenseDetail.setAmountPaid(vendorAccount.getTotalAmountPaid());
            expenseDetail.setOrganizationAccountTitle("");
            expenseDetail.setOrganizationAccountId(0l);
            expenseDetail.setUpdatedBy(loggedInUser);
            expenseDetail.setCreatedBy(loggedInUser);

            expenseDetailRepo.save(expenseDetail);


            return ResponseMapper.buildResponse(Responses.SUCCESS, vendorAccount);
        } catch (IllegalArgumentException e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }


    // ✅ Update a vendor account
    @Transactional
    public Map<String, Object> updateVendorAccount(VendorAccount vendorAccount, String loggedInUser) {
        try {
            ValidationService.validate(loggedInUser, "loggedInUser");
            ValidationService.validate(vendorAccount.getId(), "vendor account");
            ValidationService.validate(vendorAccount.getName(), "name");
            ValidationService.validate(vendorAccount.getOrganizationId(), "organization");

            Optional<VendorAccount> vendorAccountOptional = vendorAccountRepository.findByIdForUpdate(vendorAccount.getId());


            if (vendorAccountOptional.isEmpty())
                throw new IllegalArgumentException("Invalid Vendor Account!");

            VendorAccount account = vendorAccountOptional.get();

            if (vendorAccount.getOrganizationId() != account.getOrganizationId())
                throw new IllegalArgumentException("Invalid Call!");


            if (isContainsTransactionHistory(account.getId(), account.getHistoryExpenseId()))
                throw new IllegalArgumentException("Cannot be edited because it has transaction history");

            validateOpeningAmounts(vendorAccount);
            List<VendorPayment> history = vendorAccountDetailRepo.findByVendorAccountIdOrderByIdAsc(account.getId());
            if (history.size() != 1 || account.getHistoryExpenseId() == null) {
                throw new IllegalArgumentException("Opening history is missing or ambiguous; reconcile the vendor account first");
            }
            VendorPayment opening = history.get(0);
            if ((opening.getVendorPaymentType() != null
                    && opening.getVendorPaymentType() != VendorPaymentType.DIRECT_PURCHASE)
                    || Math.abs(opening.getAmountPaid() - account.getTotalAmountPaid()) > 0.000001
                    || Math.abs(opening.getCreditAmount() - account.getTotalCreditAmount()) > 0.000001) {
                throw new IllegalArgumentException("Opening history does not match the vendor account; reconcile it first");
            }
            opening.setAmountPaid(vendorAccount.getTotalAmountPaid());
            opening.setCreditAmount(vendorAccount.getTotalCreditAmount());
            opening.setBalanceAmount(vendorAccount.getTotalCreditAmount());
            opening.setVendorPaymentType(VendorPaymentType.DIRECT_PURCHASE);
            opening.setTransactionType(vendorAccount.getTotalCreditAmount() == 0 ? TransactionType.DEBIT
                    : vendorAccount.getTotalAmountPaid() == 0 ? TransactionType.CREDIT : TransactionType.DEBIT_CREDIT);
            opening.setUpdatedBy(loggedInUser);
            vendorAccountDetailRepo.save(opening);

            if (account.getHistoryExpenseId() != null) {
                Optional<Expense> expenseOptional = expenseRepo.findById(account.getHistoryExpenseId());
                if (expenseOptional.isPresent()) {
                    Expense expense = expenseOptional.get();
                    expense.setCreditAmount(vendorAccount.getTotalCreditAmount());
                    expense.setAmountPaid(vendorAccount.getTotalAmountPaid());
                    expense.setTotalAmount(vendorAccount.getTotalAmountPaid() + vendorAccount.getTotalCreditAmount());
                    expense.setPaymentStatus(getPaymentStatus(expense));
                    expense.setUpdatedBy(loggedInUser);
                    expense = expenseRepo.save(expense);

                    List<ExpenseDetail> expenseDetailList = expenseDetailRepo.findByExpenseIdOrderByCreatedDateDesc(expense.getId());

                    for (ExpenseDetail expenseDetail : expenseDetailList) {
                        expenseDetail.setAmountPaid(vendorAccount.getTotalAmountPaid());
                        expenseDetail.setOrganizationAccountId(0l);
                        expenseDetail.setUpdatedBy(loggedInUser);
                        expenseDetailRepo.save(expenseDetail);

                    }
                } else {
                    throw new IllegalArgumentException("Opening expense is missing; reconcile the vendor account first");
                }

            }

            account.setName(vendorAccount.getName());
            account.setTotalAmountPaid(vendorAccount.getTotalAmountPaid());
            account.setTotalCreditAmount(vendorAccount.getTotalCreditAmount());
            account.setTotalAmount(vendorAccount.getTotalAmount());
            account.setTotalBalanceAmount(vendorAccount.getTotalBalanceAmount());
            account.setUpdatedBy(loggedInUser);
            return ResponseMapper.buildResponse(Responses.SUCCESS, vendorAccountRepository.save(account));
        } catch (IllegalArgumentException e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }

    private void validateOpeningAmounts(VendorAccount account) {
        double paid = account.getTotalAmountPaid();
        double credit = account.getTotalCreditAmount();
        double total = account.getTotalAmount();
        if (!Double.isFinite(paid) || !Double.isFinite(credit) || !Double.isFinite(total)
                || paid < 0 || credit < 0 || total < 0
                || Math.abs(total - paid - credit) > 0.000001) {
            throw new IllegalArgumentException("Opening total must equal nonnegative paid and credit amounts");
        }
    }


    public boolean isContainsTransactionHistory(long id, Long historyExpenseId) {
        return pdcRecordRepo.existsByVendorAccountId(id)
                || vendorAccountDetailRepo.findByVendorAccountIdOrderByIdAsc(id).size() > 1
                || expenseRepo.findAllByVendorAccountId(id).stream()
                .anyMatch(expense -> !Objects.equals(expense.getId(), historyExpenseId));
    }


    // ✅ Update a vendor account
    @Transactional
    public Map<String, Object> deleteVendorAccount(Long vendorId) {
        try {
            ValidationService.validate(vendorId, "vendor account");

            Optional<VendorAccount> vendorAccountOptional = vendorAccountRepository.findByIdForUpdate(vendorId);

            if (vendorAccountOptional.isEmpty())
                throw new IllegalArgumentException("Invalid Vendor Account!");


            if (isContainsTransactionHistory(vendorId, vendorAccountOptional.get().getHistoryExpenseId()))
                throw new IllegalArgumentException("Cannot be deleted because it has transaction history");

            if (vendorAccountOptional.get().getHistoryExpenseId() != null) {
                List<ExpenseDetail> expenseDetails = expenseDetailRepo.findByExpenseIdOrderByCreatedDateDesc(vendorAccountOptional.get().getHistoryExpenseId());
                expenseDetailRepo.deleteAllInBatch(expenseDetails);
                expenseRepo.deleteById(vendorAccountOptional.get().getHistoryExpenseId());
            }
            vendorAccountDetailRepo.deleteAll(vendorAccountDetailRepo.findByVendorAccountIdOrderByIdAsc(vendorId));
            vendorAccountRepository.deleteById(vendorId);


            return ResponseMapper.buildResponse(Responses.SUCCESS, "Successfully deleted!");
        } catch (IllegalArgumentException e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }

    public Map<String, Object> addPaymentHistory(VendorPayment vendorPayment, String loggedInUser) {
        ValidationService.validate(loggedInUser, "loggedInUser");
        ValidationService.validate(vendorPayment.getVendorAccountId(), "account");
        ValidationService.validate(vendorPayment.getTransactionType(), "transaction type");
        vendorPayment.setCreatedBy(loggedInUser);
        vendorPayment.setUpdatedBy(loggedInUser);
        return ResponseMapper.buildResponse(Responses.SUCCESS, vendorAccountDetailRepo.save(vendorPayment));
    }

    // ✅ Update a vendor account
    @Transactional
    public Map<String, Object> updateVendorAccount(long id, VendorAccount updatedAccount, String loggedInUser) {
        if (updatedAccount == null || (updatedAccount.getId() != 0 && updatedAccount.getId() != id)) {
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, "Vendor account id does not match");
        }
        updatedAccount.setId(id);
        return updateVendorAccount(updatedAccount, loggedInUser);
    }

    // ✅ Delete a vendor account
    @Transactional
    public Map<String, Object> deleteVendorAccount(long id) {
        return deleteVendorAccount(Long.valueOf(id));
    }
}
