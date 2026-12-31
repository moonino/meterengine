package com.meterengine.customer.api;

import java.util.UUID;

public record CustomerName(UUID customerId, String name) {}
