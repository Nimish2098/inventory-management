package com.miyuki.Inventory.Management.customer.dto;

public record CustomerResponse(
        Long id,
        String name,
        String email,
        String address,
        String city,
        String state,
        String postalCode,
        Double latitude,
        Double longitude
) {
}
