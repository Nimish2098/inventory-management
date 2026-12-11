package com.miyuki.Inventory.Management.order.dto;

import java.time.LocalDateTime;
import java.util.List;

public record OrderResponse(
    Long id,
    Long customer_id,
    String status,
    LocalDateTime createdAt,
    List<OrderItemResponse> items,
    Long vehicleId,
    String vehiclePlate,
    String vehicleStatus,

    Long sourceWarehouseId,
    String sourceWarehouseName,
    String sourceWarehouseAddress,

    String destinationCustomerName,
    String destinationCustomerAddress,

    String driverName
) {
}