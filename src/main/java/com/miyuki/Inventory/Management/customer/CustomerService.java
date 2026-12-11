package com.miyuki.Inventory.Management.customer;

import com.miyuki.Inventory.Management.common.exception.ResourceNotFoundException;
import com.miyuki.Inventory.Management.customer.dto.CreateCustomerRequest;
import com.miyuki.Inventory.Management.customer.dto.CustomerResponse;
import com.miyuki.Inventory.Management.common.exception.ResourceNotFoundException;
import com.miyuki.Inventory.Management.user.CurrentUser;
import com.miyuki.Inventory.Management.user.UserAccountRepository;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class CustomerService {

    private final CustomerRepository customerRepository;
    private final CurrentUser currentUser;
    private final UserAccountRepository userRepository;

    public CustomerService(CustomerRepository customerRepository, CurrentUser currentUser,
                           UserAccountRepository userRepository) {
        this.customerRepository = customerRepository;
        this.currentUser = currentUser;
        this.userRepository = userRepository;
    }

    public CustomerResponse createCustomer(CreateCustomerRequest request) {
        if (request == null || request.name() == null || request.name().isBlank() || request.email() == null || request.email().isBlank()) {
            throw new IllegalArgumentException("Customer name and email are required");
        }

        if (customerRepository.findByEmailAndOwner_Id(request.email(), currentUser.id()).isPresent()) {
            throw new IllegalStateException("Customer email already exists");
        }

        Customer customer = Customer.builder()
                                    .name(request.name())
                                    .email(request.email())
                                    .address(request.address())
                                    .city(request.city())
                                    .state(request.state())
                                    .postalCode(request.postalCode())
                                    .latitude(request.latitude())
                                    .longitude(request.longitude())
                                    .owner(userRepository.findById(currentUser.id())
                                                         .orElseThrow(() -> new ResourceNotFoundException("User account not found")))
                                    .build();

        return toResponse(customerRepository.save(customer));
    }

    public List<CustomerResponse> getCustomers() {
        return customerRepository.findAllByOwner_Id(currentUser.id()).stream().map(this::toResponse).toList();
    }

    public CustomerResponse getCustomer(Long customerId) {
        return toResponse(findCustomer(customerId));
    }

    public Customer findCustomer(Long customerId) {
        return customerRepository.findByIdAndOwner_Id(customerId, currentUser.id())
                .orElseThrow(() -> new ResourceNotFoundException("Customer " + customerId + " not found"));
    }

    private CustomerResponse toResponse(Customer customer) {
        return new CustomerResponse(
            customer.getId(),
            customer.getName(),
            customer.getEmail(),
            customer.getAddress(),
            customer.getCity(),
            customer.getState(),
            customer.getPostalCode(),
            customer.getLatitude(),
            customer.getLongitude()
        );
    }
}
