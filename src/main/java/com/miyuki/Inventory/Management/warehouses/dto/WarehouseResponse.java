package com.miyuki.Inventory.Management.warehouses.dto;

public record WarehouseResponse(
    Long id,
    String code,
    String name,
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