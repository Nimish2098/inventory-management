package com.miyuki.Inventory.Management.customer.dto;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;

public record CreateCustomerRequest(
    @NotBlank(message = "Customer name is required")
    String name,

    @NotBlank(message = "Customer email is required")
    @Email(message = "Invalid email format")
    String email,

    String address,
    String city,
    String state,
    String postalCode,

    @DecimalMin(value = "-90.0", message = "Latitude must be between -90 and 90")
    @DecimalMax(value = "90.0", message = "Latitude must be between -90 and 90")
    Double latitude,

    @DecimalMin(value = "-180.0", message = "Longitude must be between -180 and 180")
    @DecimalMax(value = "180.0", message = "Longitude must be between -180 and 180")
    Double longitude
) {
  @AssertTrue(message = "Both latitude and longitude must be provided together")
  public boolean isCoordinatePairValid() {
    return (latitude == null) == (longitude == null);
  }
}