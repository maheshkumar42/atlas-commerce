package com.atlascommerce.fulfillment.internal.web;

import com.atlascommerce.fulfillment.internal.application.ShipmentSummary;
import com.atlascommerce.fulfillment.internal.application.ShipmentView;
import com.atlascommerce.fulfillment.internal.application.WarehouseWork;
import com.atlascommerce.fulfillment.internal.domain.ShipmentState;
import com.atlascommerce.platform.Access;
import com.atlascommerce.platform.CurrentUser;
import com.atlascommerce.platform.PageRequest;
import com.atlascommerce.platform.PageView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.security.Principal;
import java.util.UUID;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The work of the warehouse: pick, pack, ship, and follow the parcel until it arrives. */
@RestController
@PreAuthorize(Access.MANAGE_SHIPMENTS)
@RequestMapping("/api/v1/shipments")
class ShipmentController {

  record ShipRequest(
      @NotBlank @Size(max = 50) String carrier,
      @NotNull @Pattern(regexp = "[A-Za-z0-9-]{5,40}") String trackingNumber) {}

  record NoteRequest(@NotBlank @Size(max = 200) String note) {}

  record FailureRequest(@NotBlank @Size(max = 200) String reason) {}

  private final WarehouseWork work;

  ShipmentController(WarehouseWork work) {
    this.work = work;
  }

  /** Oldest first. State REQUESTED shows what has to be picked next. */
  @GetMapping
  PageView<ShipmentSummary> findAll(
      @RequestParam(required = false) ShipmentState state,
      @RequestParam(required = false) UUID warehouseId,
      @Valid @ParameterObject @ModelAttribute PageRequest page) {
    return work.findAll(state, warehouseId, page.page(), page.size());
  }

  @GetMapping("/{id}")
  ShipmentView get(@PathVariable UUID id) {
    return work.get(id);
  }

  /** Reserves the work for the current user. */
  @PostMapping("/{id}/pick")
  ShipmentView pick(@PathVariable UUID id, Principal picker) {
    return work.startPicking(id, CurrentUser.id(picker));
  }

  /** The customer can no longer cancel, and we take the money. */
  @PostMapping("/{id}/pack")
  ShipmentView pack(@PathVariable UUID id) {
    return work.pack(id);
  }

  /** Only possible in state READY_TO_SHIP, when the order is paid. */
  @PostMapping("/{id}/ship")
  ShipmentView ship(@PathVariable UUID id, @Valid @RequestBody ShipRequest request) {
    return work.ship(id, request.carrier(), request.trackingNumber());
  }

  /** Adds news about a parcel on its way. The customer can read it. */
  @PostMapping("/{id}/notes")
  ShipmentView addNote(@PathVariable UUID id, @Valid @RequestBody NoteRequest request) {
    return work.addNote(id, request.note());
  }

  @PostMapping("/{id}/deliver")
  ShipmentView deliver(@PathVariable UUID id) {
    return work.deliver(id);
  }

  /** The carrier has given up. The customer can read the reason, and gets the money back. */
  @PostMapping("/{id}/fail")
  ShipmentView fail(@PathVariable UUID id, @Valid @RequestBody FailureRequest request) {
    return work.failDelivery(id, request.reason());
  }
}
