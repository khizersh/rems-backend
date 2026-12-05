package com.rem.backend.dto.analytic;

import lombok.Data;

@Data
public class RevenueCashFlowRequest {
    private Long accountId;
    private String startDate;
    private String endDate;
    private String direction = "ALL";
    private int page = 0;
    private int size = 10;
}
