package com.coffeeshop.owner;

import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(path = "/api/v1/owner", produces = MediaType.APPLICATION_JSON_VALUE)
public class OwnerController {

    private final OwnerAuthService ownerAuthService;
    private final OwnerOrderService ownerOrderService;

    public OwnerController(OwnerAuthService ownerAuthService, OwnerOrderService ownerOrderService) {
        this.ownerAuthService = ownerAuthService;
        this.ownerOrderService = ownerOrderService;
    }

    @GetMapping("/orders")
    public PaidOrdersResponse paidOrders(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestParam(value = "status", required = false) String status) {
        ownerAuthService.requireOwner(authorization);
        return ownerOrderService.paidOrders(status);
    }
}
