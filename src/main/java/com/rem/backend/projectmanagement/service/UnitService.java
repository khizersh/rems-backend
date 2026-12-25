package com.rem.backend.projectmanagement.service;

import com.rem.backend.dto.unit.UnitDetails;
import com.rem.backend.paymentschedulemanagement.entity.PaymentSchedule;
import com.rem.backend.projectmanagement.entity.Unit;
import com.rem.backend.projectmanagement.entity.Floor;
import com.rem.backend.projectmanagement.entity.Project;
import com.rem.backend.enums.PaymentPlanType;
import com.rem.backend.enums.PaymentScheduleType;
import com.rem.backend.paymentschedulemanagement.repository.PaymentScheduleRepository;
import com.rem.backend.projectmanagement.repository.ProjectRepo;
import com.rem.backend.projectmanagement.repository.UnitRepo;
import com.rem.backend.projectmanagement.repository.FloorRepo;
import com.rem.backend.paymentschedulemanagement.service.PaymentSchedulerService;
import com.rem.backend.utility.ResponseMapper;
import com.rem.backend.utility.Responses;
import com.rem.backend.utility.ValidationService;
import jakarta.transaction.Transactional;
import lombok.AllArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.interceptor.TransactionAspectSupport;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Optional;
import java.util.List;

import static com.rem.backend.utility.Utility.RESPONSE_CODE;
import static com.rem.backend.utility.ValidationService.validatePaymentScheduler;

@Service
@AllArgsConstructor
public class UnitService {


    private final UnitRepo unitRepo;
    private final FloorRepo floorRepo;
    private final ProjectRepo projectRepo;
    private final PaymentScheduleRepository paymentScheduleRepository;
    private final PaymentSchedulerService paymentSchedulerService;


    public Map<String, Object> getUnitByFloor(long floorId, Pageable pageable) {
        try {
            ValidationService.validate(floorId, "floor id");
            Page<Unit> units = unitRepo.findByFloorId(floorId, pageable);

            units.getContent().forEach(unit -> {
                floorRepo.findById(unit.getFloorId()).ifPresent(floor -> {
                    unit.setFloorNo(floor.getFloor());
                    projectRepo.findById(floor.getProjectId()).ifPresent(project -> {
                        unit.setProjectName(project.getName());
                    });
                });
            });


            return ResponseMapper.buildResponse(Responses.SUCCESS, units);

        } catch (IllegalArgumentException e) {
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            e.printStackTrace();
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }


    public Map<String, Object> getUnitDetailsByUnit(long unitId) {
        try {
            ValidationService.validate(unitId, "unit id");

            UnitDetails unitDetails = null;

            Optional<Unit> unitOptional = unitRepo.findById(unitId);
            if (unitOptional.isPresent()) {
                Optional<Floor> optionalFloor = floorRepo.findById(unitOptional.get().getFloorId());
                if (optionalFloor.isPresent()) {
                    String projectName = projectRepo.findProjectNameById(optionalFloor.get().getProjectId());

                    Optional<PaymentSchedule> paymentScheduleOptional = paymentScheduleRepository.findByUnitIdAndPaymentScheduleTypeAndIsActiveTrue(unitId, PaymentScheduleType.BUILDER);

                    if (paymentScheduleOptional.isPresent()) {
                        unitDetails = new UnitDetails();
                        unitDetails.setUnitId(unitOptional.get().getId());
                        unitDetails.setUnitSerial(unitOptional.get().getSerialNo());
                        unitDetails.setFloorId(optionalFloor.get().getId());
                        unitDetails.setFloorNo(optionalFloor.get().getFloor());
                        unitDetails.setProjectId(optionalFloor.get().getProjectId());
                        unitDetails.setProjectName(projectName);
                        unitDetails.setTotalAmount(paymentScheduleOptional.get().getTotalAmount());
                    }

                }
            }

            return ResponseMapper.buildResponse(Responses.SUCCESS, unitDetails);

        } catch (IllegalArgumentException e) {
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            e.printStackTrace();
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }


    public Map<String, Object> getUnitByUnitId(long unitId) {
        try {
            ValidationService.validate(unitId, "unit id");

            Optional<Unit> unitOptional = unitRepo.findById(unitId);
            Unit unit = null;
            if (unitOptional.isPresent()) {
                unit = unitOptional.get();
                PaymentSchedule paymentScheduleOptional = paymentSchedulerService.getPaymentDetailsByUnitId(unitId, PaymentScheduleType.BUILDER);
                unit.setPaymentSchedule(paymentScheduleOptional);

            } else {
                return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, "UNIT NOT FOUND!");
            }

            return ResponseMapper.buildResponse(Responses.SUCCESS, unit);

        } catch (IllegalArgumentException e) {
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            e.printStackTrace();
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }


    public Map<String, Object> getUnitIdSerialByFloor(long floorId) {
        try {
            ValidationService.validate(floorId, "floor id");
            List<Map<String, Object>> units = unitRepo.findAllUnitByFloorIdAndIsBookedFalse(floorId);
            return ResponseMapper.buildResponse(Responses.SUCCESS, units);

        } catch (IllegalArgumentException e) {
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            e.printStackTrace();
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }



    public Map<String, Object> getAllUnitIdSerialByFloor(long floorId) {
        try {
            ValidationService.validate(floorId, "floor id");
            List<Unit> units = unitRepo.findByFloorId(floorId);
            return ResponseMapper.buildResponse(Responses.SUCCESS, units);

        } catch (IllegalArgumentException e) {
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            e.printStackTrace();
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }


    @Transactional
    public Map<String, Object> addOrUpdateUnit(Unit unit, String loggedInUser) {
        try {
            if (unit.getFloorId() <= 0) {
                throw new IllegalArgumentException("Floor id must be greater than zero");
            }
            Floor requestedFloor = floorRepo.findById(unit.getFloorId())
                    .orElseThrow(() -> new IllegalArgumentException("Floor not found"));
            Floor existingFloor = null;
            if (unit.getId() > 0) {
                Unit existing = unitRepo.findById(unit.getId())
                        .orElseThrow(() -> new IllegalArgumentException("Unit not found"));
                existingFloor = floorRepo.findById(existing.getFloorId())
                        .orElseThrow(() -> new IllegalArgumentException("Unit floor not found"));
                if (existingFloor.getProjectId() != requestedFloor.getProjectId()) {
                    throw new IllegalArgumentException("Unit cannot be moved to a different project");
                }
            }
            Project project = projectRepo.findByProjectIdAndIsActiveTrue(requestedFloor.getProjectId())
                    .orElseThrow(() -> new IllegalArgumentException("Active project not found"));
            projectRepo.findActiveForUpdate(project.getProjectId(), project.getOrganizationId())
                    .orElseThrow(() -> new IllegalArgumentException("Active project not found"));

            if (unit.getId() > 0) {
                Unit existing = unitRepo.findByIdForUpdate(unit.getId())
                        .orElseThrow(() -> new IllegalArgumentException("Unit not found"));
                if (unit.getCostAllocationWeight() == null) {
                    unit.setCostAllocationWeight(existing.getCostAllocationWeight() == null
                            ? BigDecimal.ONE : existing.getCostAllocationWeight());
                }
            } else if (unit.getCostAllocationWeight() == null) {
                unit.setCostAllocationWeight(BigDecimal.ONE);
            }
            if (unit.getCostAllocationWeight().signum() <= 0) {
                throw new IllegalArgumentException("Cost allocation weight must be greater than zero");
            }

            ValidationService.validate(unit.getSerialNo(), "unit serial no");
            ValidationService.validate(unit.getAmount(), "amount");
            ValidationService.validate(unit.getSquareFoot(), "square yards");
            ValidationService.validate(unit.getUnitType(), "unit type");
            ValidationService.validate(unit.getFloorId(), "floor id");
            unit.setCreatedBy(loggedInUser);
            unit.setUpdatedBy(loggedInUser);

            PaymentSchedule paymentSchedule = unit.getPaymentSchedule();

            unit.setAmount(paymentSchedule.getActualAmount() + paymentSchedule.getMiscellaneousAmount() + paymentSchedule.getDevelopmentAmount());


            Unit unitSaved = unitRepo.save(unit);

            paymentSchedule.setCreatedBy(loggedInUser);
            paymentSchedule.setUpdatedBy(loggedInUser);

            validatePaymentScheduler(paymentSchedule);

            paymentSchedule.setCreatedBy(loggedInUser);
            paymentSchedule.setUpdatedBy(loggedInUser);
            paymentSchedule.setUnit(unitSaved);
            paymentSchedule.setPaymentScheduleType(PaymentScheduleType.BUILDER);
            paymentSchedule.setPaymentPlanType(unitSaved.getPaymentPlanType());



            Map<String, Object> createPaymentScheduler = paymentSchedulerService.createSchedule(paymentSchedule, unitSaved.getPaymentPlanType());
            if (createPaymentScheduler != null) {
                // Set type to CUSTOMER and associate with unit
                PaymentSchedule savedSchedule = null;
                if (!createPaymentScheduler.get(RESPONSE_CODE).equals(Responses.SUCCESS.getResponseCode())) {
                   throw new IllegalArgumentException(createPaymentScheduler.get("data").toString());
                }

            }
            return ResponseMapper.buildResponse(Responses.SUCCESS, unitSaved);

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

}
