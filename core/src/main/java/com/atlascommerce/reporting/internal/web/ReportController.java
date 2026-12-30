package com.atlascommerce.reporting.internal.web;

import com.atlascommerce.platform.Access;
import com.atlascommerce.reporting.internal.application.OperationsReports;
import com.atlascommerce.reporting.internal.application.SalesReports;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.format.annotation.DateTimeFormat.ISO;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Reports about orders by the day they were placed. */
@RestController
@PreAuthorize(Access.READ_REPORTS)
@RequestMapping("/api/v1/reports")
class ReportController {

  /** Both days are included. Without values, it is the last 30 days. */
  record Period(
      @DateTimeFormat(iso = ISO.DATE) LocalDate from,
      @DateTimeFormat(iso = ISO.DATE) LocalDate to) {

    Period {
      to = to == null ? LocalDate.now(ZoneOffset.UTC) : to;
      from = from == null ? to.minusDays(29) : from;
    }

    @AssertTrue(message = "must be a period of 1 to 366 days")
    boolean isPeriod() {
      return !from.isAfter(to) && to.isBefore(from.plusDays(366));
    }
  }

  private final SalesReports reports;
  private final OperationsReports operations;

  ReportController(SalesReports reports, OperationsReports operations) {
    this.reports = reports;
    this.operations = operations;
  }

  @GetMapping("/sales")
  List<SalesReports.Day> sales(@Valid @ParameterObject @ModelAttribute Period period) {
    return reports.findDays(period.from(), period.to());
  }

  @GetMapping("/best-sellers")
  List<SalesReports.BestSeller> bestSellers(@Valid @ParameterObject @ModelAttribute Period period) {
    return reports.findBestSellers(period.from(), period.to());
  }

  /** The days are those of the payments. */
  @GetMapping("/payments")
  List<OperationsReports.PaymentDay> payments(
      @Valid @ParameterObject @ModelAttribute Period period) {
    return operations.findPaymentDays(period.from(), period.to());
  }

  @GetMapping("/shipping")
  List<OperationsReports.ShippingDay> shipping(
      @Valid @ParameterObject @ModelAttribute Period period) {
    return operations.findShippingDays(period.from(), period.to());
  }
}
