package com.miyuki.Inventory.Management.order;

import com.miyuki.Inventory.Management.common.exception.InsufficientStockException;
import com.miyuki.Inventory.Management.common.exception.ResourceNotFoundException;
import com.miyuki.Inventory.Management.customer.Customer;
import com.miyuki.Inventory.Management.customer.CustomerService;
import com.miyuki.Inventory.Management.logistics.fleet.Vehicle;
import com.miyuki.Inventory.Management.logistics.fleet.VehicleRepository;
import com.miyuki.Inventory.Management.logistics.fleet.VehicleStatus;
import com.miyuki.Inventory.Management.order.dto.CreateOrderItemRequest;
import com.miyuki.Inventory.Management.order.dto.CreateOrderRequest;
import com.miyuki.Inventory.Management.order.dto.OrderItemResponse;
import com.miyuki.Inventory.Management.order.dto.OrderResponse;
import com.miyuki.Inventory.Management.product.Product;
import com.miyuki.Inventory.Management.product.ProductRepository;
import com.miyuki.Inventory.Management.stock.model.InventoryItem;
import com.miyuki.Inventory.Management.stock.repository.InventoryitemRepository;
import com.miyuki.Inventory.Management.stock.model.StockMovement;
import com.miyuki.Inventory.Management.stock.repository.StockMovementRepository;
import com.miyuki.Inventory.Management.stock.model.StockMovementType;
import com.miyuki.Inventory.Management.user.CurrentUser;
import com.miyuki.Inventory.Management.warehouses.Warehouse;
import com.miyuki.Inventory.Management.warehouses.WarehouseRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

@Service
public class OrderService {

    private final OrderRepository orderRepository;
    private final CustomerService customerService;
    private final ProductRepository productRepository;
    private final WarehouseRepository warehouseRepository;
    private final InventoryitemRepository inventoryitemRepository;
    private final StockMovementRepository stockMovementRepository;
    private final CurrentUser currentUser;
    private final VehicleRepository vehicleRepository;

    public OrderService(OrderRepository orderRepository,
                       CustomerService customerService,
                       ProductRepository productRepository,
                       WarehouseRepository warehouseRepository,
                       InventoryitemRepository inventoryitemRepository,
                       StockMovementRepository stockMovementRepository,
                       CurrentUser currentUser,
                        VehicleRepository vehicleRepository
    ) {
        this.orderRepository = orderRepository;
        this.customerService = customerService;
        this.productRepository = productRepository;
        this.warehouseRepository = warehouseRepository;
        this.inventoryitemRepository = inventoryitemRepository;
        this.stockMovementRepository = stockMovementRepository;
        this.currentUser = currentUser;
        this.vehicleRepository = vehicleRepository;
    }

    @Transactional
    public OrderResponse createOrder(CreateOrderRequest request) {
        if (request == null || request.customer_id() == null || request.items() == null || request.items().isEmpty()) {
            throw new IllegalArgumentException("Customer and at least one order item are required");
        }

        Map<InventoryKey, Long> requestedQuantities = new TreeMap<>(
                Comparator.comparing(InventoryKey::productId).thenComparing(InventoryKey::warehouseId));
        for (CreateOrderItemRequest itemRequest : request.items()) {
            validateItem(itemRequest);
            InventoryKey key = new InventoryKey(itemRequest.product_id(), itemRequest.warehouse_id());
            try {
                requestedQuantities.merge(key, itemRequest.quantity(), Math::addExact);
            } catch (ArithmeticException exception) {
                throw new IllegalArgumentException("Combined item quantity is too large");
            }
        }

        Customer customer = customerService.findCustomer(request.customer_id());
        Order order = new Order();
        order.setCustomer(customer);
        order.setStatus(OrderStatus.PENDING);

        for (Map.Entry<InventoryKey, Long> requestedItem : requestedQuantities.entrySet()) {
            InventoryKey key = requestedItem.getKey();
            Product product = productRepository.findByIdAndOwner_Id(key.productId(), currentUser.id())
                    .orElseThrow(() -> new ResourceNotFoundException("Product " + key.productId() + " not found"));
            Warehouse warehouse = warehouseRepository.findByIdAndOwner_Id(key.warehouseId(), currentUser.id())
                    .orElseThrow(() -> new ResourceNotFoundException("Warehouse " + key.warehouseId() + " not found"));

            InventoryItem inventoryItem = inventoryitemRepository.findByProductIdAndWarehouseIdForUpdate(
                    key.productId(), key.warehouseId(), currentUser.id()).orElseThrow(() ->
                    new InsufficientStockException("Inventory item for product " + key.productId() + " at warehouse " + key.warehouseId() + " not found"));

            long quantity = requestedItem.getValue();
            if (inventoryItem.getQuantity() < quantity) {
                throw new InsufficientStockException("Insufficient stock for product " + product.getId() + " in warehouse " + warehouse.getId());
            }

            inventoryItem.setQuantity(inventoryItem.getQuantity() - quantity);
            inventoryitemRepository.save(inventoryItem);
            recordMovement(inventoryItem, -quantity, StockMovementType.OUTBOUND);

            OrderItem orderItem = new OrderItem();
            orderItem.setProduct(product);
            orderItem.setWarehouse(warehouse);
            orderItem.setQuantity(quantity);
            order.addItem(orderItem);
        }

        Order savedOrder = orderRepository.save(order);
        return toResponse(savedOrder);
    }

    @Transactional(readOnly = true)
    public List<OrderResponse> getOrders() {
        return orderRepository.findAllByCustomer_Owner_Id(currentUser.id()).stream().map(this::toResponse).toList();
    }

    @Transactional(readOnly = true)
    public OrderResponse getOrder(Long orderId) {
        return toResponse(findOrder(orderId));
    }

    @Transactional(readOnly = true)
    public List<OrderResponse> getPendingOrders() {
        return orderRepository.findByStatusAndCustomer_Owner_Id(OrderStatus.PENDING, currentUser.id())
                .stream().map(this::toResponse).toList();
    }

    @Transactional
    public OrderResponse cancelOrder(Long orderId) {
        Order order = orderRepository.findByIdForUpdate(orderId, currentUser.id())
                .orElseThrow(() -> new ResourceNotFoundException("Order " + orderId + " not found"));
        if (order.getStatus() == OrderStatus.CANCELLED) {
            return toResponse(order);
        }
        if (order.getStatus() != OrderStatus.PENDING) {
            throw new IllegalStateException("Only pending orders can be cancelled");
        }

        List<OrderItem> items = order.getItems().stream()
                .sorted(Comparator.comparing((OrderItem item) -> item.getProduct().getId())
                        .thenComparing(item -> item.getWarehouse().getId()))
                .toList();
        for (OrderItem item : items) {
            InventoryItem inventoryItem = inventoryitemRepository.findByProductIdAndWarehouseIdForUpdate(
                    item.getProduct().getId(), item.getWarehouse().getId(), currentUser.id()).orElseThrow(() ->
                    new ResourceNotFoundException("Inventory item for product " + item.getProduct().getId()
                            + " at warehouse " + item.getWarehouse().getId() + " not found"));

            inventoryItem.setQuantity(Math.addExact(inventoryItem.getQuantity(), item.getQuantity()));
            inventoryitemRepository.save(inventoryItem);
            recordMovement(inventoryItem, item.getQuantity(), StockMovementType.INBOUND);
        }

        order.setStatus(OrderStatus.CANCELLED);
        return toResponse(orderRepository.save(order));
    }

    private Order findOrder(Long orderId) {
        return orderRepository.findByIdAndCustomer_Owner_Id(orderId, currentUser.id())
                .orElseThrow(() -> new ResourceNotFoundException("Order " + orderId + " not found"));
    }

    private void validateItem(CreateOrderItemRequest itemRequest) {
        if (itemRequest == null) {
            throw new IllegalArgumentException("Order item is required");
        }
        if (itemRequest.product_id() == null || itemRequest.warehouse_id() == null || itemRequest.quantity() == null || itemRequest.quantity() <= 0) {
            throw new IllegalArgumentException("Product, warehouse, and a positive quantity are required");
        }
    }

    private void recordMovement(InventoryItem item, long quantity, StockMovementType type) {
        StockMovement movement = new StockMovement();
        movement.setInventoryItem(item);
        movement.setQuantityChange(quantity);
        movement.setType(type);
        stockMovementRepository.save(movement);
    }

    private OrderResponse toResponse(Order order) {

        List<OrderItemResponse> items = new ArrayList<>();

        for (OrderItem item : order.getItems()) {
            items.add(new OrderItemResponse(
                item.getId(),
                item.getProduct().getId(),
                item.getWarehouse().getId(),
                item.getQuantity()
            ));
        }

        // Source warehouse
        Warehouse warehouse = order.getItems().isEmpty()
                              ? null
                              : order.getItems().get(0).getWarehouse();

        // Destination customer
        Customer customer = order.getCustomer();

        // Assigned vehicle and driver
        Vehicle vehicle = order.getVehicle();

        String driverName = (
                                vehicle == null || vehicle.getDriver() == null
                            ) ? null : vehicle.getDriver().getFullName();

        return new OrderResponse(
            order.getId(),
            customer.getId(),
            order.getStatus().name(),
            order.getCreatedAt(),
            items,

            // Vehicle
            vehicle == null ? null : vehicle.getId(),
            vehicle == null ? null : vehicle.getPlate(),
            vehicle == null ? null : vehicle.getStatus().name(),

            // Source warehouse
            warehouse == null ? null : warehouse.getId(),
            warehouse == null ? null : warehouse.getName(),
            warehouse == null ? null : formatAddress(
                warehouse.getAddress(),
                warehouse.getCity(),
                warehouse.getState(),
                warehouse.getPostalCode()
            ),

            // Destination customer
            customer.getName(),
            formatAddress(
                customer.getAddress(),
                customer.getCity(),
                customer.getState(),
                customer.getPostalCode()
            ),

            // Driver
            driverName
        );
    }
    @Transactional
    public OrderResponse assignVehicle(Long orderId, Long vehicleId) {

        // 1. Lock and retrieve the order belonging to the current user
        Order order = orderRepository.findByIdForUpdate(orderId, currentUser.id())
                                     .orElseThrow(() ->
                                                      new ResourceNotFoundException("Order " + orderId + " not found"));

        // 2. Validate order status
        if (order.getStatus() != OrderStatus.CONFIRMED) {
            throw new IllegalStateException(
                "Only confirmed orders can be assigned a vehicle");
        }

        // 3. Prevent reassignment
        if (order.getVehicle() != null) {
            throw new IllegalStateException(
                "A vehicle is already assigned to this order");
        }

        // 4. Ensure all order items belong to one warehouse
        Set<Long> warehouseIds = order.getItems().stream()
                                      .map(item -> item.getWarehouse().getId())
                                      .collect(Collectors.toSet());

        if (warehouseIds.size() != 1) {
            throw new IllegalStateException(
                "All order items must belong to the same warehouse");
        }

        // 5. Validate customer coordinates
        Customer customer = order.getCustomer();

        if (!hasValidCoordinates(customer.getLatitude(), customer.getLongitude())) {
            throw new IllegalStateException(
                "Customer location coordinates are missing or invalid");
        }

        // 6. Validate warehouse coordinates
        Warehouse warehouse = order.getItems().get(0).getWarehouse();

        if (!hasValidCoordinates(warehouse.getLatitude(), warehouse.getLongitude())) {
            throw new IllegalStateException(
                "Warehouse location coordinates are missing or invalid");
        }

        // 7. Lock the shared vehicle
        Vehicle vehicle = vehicleRepository.findByIdForUpdate(vehicleId)
                                           .orElseThrow(() ->
                                                            new ResourceNotFoundException("Vehicle " + vehicleId + " not found"));

        // 8. Check availability
        if (vehicle.getStatus() != VehicleStatus.AVAILABLE) {
            throw new IllegalStateException(
                "Vehicle is not available for assignment");
        }

        // 9. Assign vehicle
        order.setVehicle(vehicle);

        // 10. Update vehicle status
        vehicle.setStatus(VehicleStatus.ON_ROUTE);

        vehicleRepository.save(vehicle);

        Order savedOrder = orderRepository.save(order);

        return toResponse(savedOrder);
    }

    private boolean hasValidCoordinates(Double latitude, Double longitude) {
        return latitude != null
               && longitude != null
               && latitude >= -90
               && latitude <= 90
               && longitude >= -180
               && longitude <= 180;
    }
    private record InventoryKey(Long productId, Long warehouseId) {
    }
    @Transactional
    public OrderResponse confirmOrder(Long orderId) {

        Order order = orderRepository.findByIdForUpdate(orderId, currentUser.id())
                                     .orElseThrow(() ->
                                                      new ResourceNotFoundException("Order " + orderId + " not found"));

        if (order.getStatus() == OrderStatus.CONFIRMED) {
            return toResponse(order);
        }

        if (order.getStatus() != OrderStatus.PENDING) {
            throw new IllegalStateException(
                "Only pending orders can be confirmed");
        }

        order.setStatus(OrderStatus.CONFIRMED);

        return toResponse(orderRepository.save(order));
    }
    private String formatAddress(
        String address,
        String city,
        String state,
        String postalCode
    ) {
        return java.util.stream.Stream.of(
                       address, city, state, postalCode
                   )
                                      .filter(value -> value != null && !value.isBlank())
                                      .collect(Collectors.joining(", "));
    }
}
