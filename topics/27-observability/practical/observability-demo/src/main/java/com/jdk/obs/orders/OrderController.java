package com.jdk.obs.orders;

import java.math.BigDecimal;
import java.net.URI;
import java.util.NoSuchElementException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Every request here is timed automatically as http.server.requests, tagged with the URI TEMPLATE (/orders/{id}). */
@RestController
@RequestMapping("/orders")
class OrderController {

    record PlaceOrder(String sku, int quantity, BigDecimal unitPrice) { }

    private final OrderService orders;

    OrderController(OrderService orders) {
        this.orders = orders;
    }

    @PostMapping
    ResponseEntity<Order> place(@RequestHeader(value = "X-Channel", defaultValue = "web") String channel,
                                @RequestBody PlaceOrder request) {
        Order order = orders.place(channel, request.sku(), request.quantity(), request.unitPrice());
        return ResponseEntity.created(URI.create("/orders/" + order.id())).body(order);
    }

    @GetMapping("/{id}")
    Order find(@PathVariable String id) {
        return orders.find(id);
    }

    @PostMapping("/{id}/ship")
    Order ship(@PathVariable String id) {
        return orders.ship(id);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail badRequest(IllegalArgumentException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    @ExceptionHandler(NoSuchElementException.class)
    ProblemDetail notFound(NoSuchElementException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
    }
}
