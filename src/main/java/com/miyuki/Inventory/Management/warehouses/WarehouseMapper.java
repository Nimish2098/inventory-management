package com.miyuki.Inventory.Management.warehouses;

import com.miyuki.Inventory.Management.warehouses.dto.CreateWarehouseRequest;
import com.miyuki.Inventory.Management.warehouses.dto.UpdateWarehouseRequest;
import com.miyuki.Inventory.Management.warehouses.dto.WarehouseResponse;
import org.springframework.stereotype.Component;

@Component
public class WarehouseMapper {

    public Warehouse toEntity(CreateWarehouseRequest request) {
        Warehouse warehouse = new Warehouse();
        warehouse.setCode(request.code().trim().toUpperCase());
        warehouse.setName(request.name().trim());
        warehouse.setCapacity(request.capacity());
        warehouse.setActive(true);
        warehouse.setAddress(request.address());
        warehouse.setCity(request.city());
        warehouse.setState(request.state());
        warehouse.setPostalCode(request.postalCode());
        warehouse.setLatitude(request.latitude());
        warehouse.setLongitude(request.longitude());
        return warehouse;
    }

    public void updateEntity(
        UpdateWarehouseRequest request,
        Warehouse warehouse
    ) {
        warehouse.setCode(request.code().trim().toUpperCase());
        warehouse.setName(request.name().trim());
        warehouse.setCapacity(request.capacity());
        warehouse.setActive(request.isActive());
        warehouse.setAddress(request.address());
        warehouse.setCity(request.city());
        warehouse.setState(request.state());
        warehouse.setPostalCode(request.postalCode());
        warehouse.setLatitude(request.latitude());
        warehouse.setLongitude(request.longitude());
    }

    public WarehouseResponse toResponse(Warehouse warehouse) {
        return new WarehouseResponse(
            warehouse.getId(),
            warehouse.getCode(),
            warehouse.getName(),
            warehouse.getCapacity(),
            warehouse.isActive(),
            warehouse.getAddress(),
            warehouse.getCity(),
            warehouse.getState(),
            warehouse.getPostalCode(),
            warehouse.getLatitude(),
            warehouse.getLongitude()
        );
    }
}