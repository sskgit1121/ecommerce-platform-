package com.ssk.order.dto;

import com.ssk.order.model.ReportJob;

import jakarta.validation.constraints.NotNull;

public record ReportJobRequest(@NotNull ReportJob.ReportType reportType) {}
