package com.miyuki.Inventory.Management.warehouses.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record UpdateWarehouseRequest(
    @NotBlank
    @Size(max = 50)
    String code,

    @NotBlank
    @Size(max = 150)
    String name,

    @NotNull
    @Min(1)
    Integer capacity,

    boolean isActive,

    String address,
    String city,
    String state,
    String postalCode,
    Double latitude,
    Double longitude
) {
}
