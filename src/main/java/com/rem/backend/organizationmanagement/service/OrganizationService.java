package com.rem.backend.organizationmanagement.service;

import com.rem.backend.organizationmanagement.entity.Organization;
import com.rem.backend.accountingmanagement.service.InventoryAdjustmentAccountSetup;
import com.rem.backend.accountingmanagement.service.ProjectCostOfSalesAccountSetup;
import com.rem.backend.organizationmanagement.repository.OrganizationRepo;
import com.rem.backend.utility.ResponseMapper;
import com.rem.backend.utility.Responses;
import com.rem.backend.utility.ValidationService;
import lombok.AllArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;

import java.util.Map;
import java.util.Optional;

@Service
@AllArgsConstructor
public class OrganizationService {

    private final OrganizationRepo organizationRepo;
    private final InventoryAdjustmentAccountSetup inventoryAdjustmentAccountSetup;
    private final ProjectCostOfSalesAccountSetup projectCostOfSalesAccountSetup;

    public Map<String, Object> getOrganizationById(long id) {
        try {
            ValidationService.validate(id, "id");
            Optional<Organization> organizationOptional = organizationRepo.findByOrganizationIdAndIsActiveTrue(id);

            if (organizationOptional.isPresent())
                return ResponseMapper.buildResponse(Responses.SUCCESS, organizationOptional.get());

            return ResponseMapper.buildResponse(Responses.NO_DATA_FOUND, null);
        } catch (IllegalArgumentException e) {
            e.printStackTrace();
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            e.printStackTrace();
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }


    @Transactional
    public Map<String, Object> createOrganization(Organization organization, String loggedInUser) {
        try {
            ValidationService.validate(organization.getName(), "name");
            ValidationService.validate(organization.getAddress(), "address");
            if (organization.getOrganizationId() != 0) {
                throw new IllegalArgumentException("Organization ID must not be supplied when creating an organization");
            }
            organization.setCreatedBy(loggedInUser);
            organization.setUpdatedBy(loggedInUser);
            Organization organizationSaved = organizationRepo.save(organization);
            inventoryAdjustmentAccountSetup.createForNewOrganization(organizationSaved);
            projectCostOfSalesAccountSetup.createForNewOrganization(organizationSaved);
            return ResponseMapper.buildResponse(Responses.SUCCESS, organizationSaved);
        } catch (IllegalArgumentException e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            e.printStackTrace();
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }

    public Map<String, Object> updateOrganization(Organization organization, String loggedInUser) {
        try {
            ValidationService.validate(organization.getOrganizationId(), "organization id");
            ValidationService.validate(organization.getName(), "name");
            ValidationService.validate(organization.getAddress(), "address");
            organization.setCreatedBy(loggedInUser);
            organization.setUpdatedBy(loggedInUser);

            if (!organizationRepo.existsById(organization.getOrganizationId()))
                throw new IllegalArgumentException("Invalid organization");

            Organization organizationSaved = organizationRepo.save(organization);
            return ResponseMapper.buildResponse(Responses.SUCCESS, organizationSaved);
        } catch (IllegalArgumentException e) {
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            e.printStackTrace();
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }

    public Map<String, Object> deActivate(long id, String loggedInUser) {
        try {
            ValidationService.validate(id, "id");
            Optional<Organization> organizationOptional = organizationRepo.findByOrganizationIdAndIsActiveTrue(id);
            if (organizationOptional.isPresent()) {
                Organization organization = organizationOptional.get();
                organization.setUpdatedBy(loggedInUser);
                organization.setActive(false);
                return ResponseMapper.buildResponse(Responses.SUCCESS, organizationRepo.save(organization));
            }
            return ResponseMapper.buildResponse(Responses.NO_DATA_FOUND, null);

        } catch (IllegalArgumentException e) {
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            e.printStackTrace();
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }

}
