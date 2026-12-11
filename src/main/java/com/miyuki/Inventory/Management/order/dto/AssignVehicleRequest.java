package com.miyuki.Inventory.Management.order.dto;

import jakarta.validation.constraints.NotNull;

public record AssignVehicleRequest(
    @NotNull
    Long vehicleId
) {
}