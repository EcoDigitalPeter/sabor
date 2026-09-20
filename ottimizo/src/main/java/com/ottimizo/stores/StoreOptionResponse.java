package com.ottimizo.stores;

import java.math.BigDecimal;

public record StoreOptionResponse(
    Long id,
    String name,
    String province,
    String city,
    String neighborhood,
    String addressLine,
    String contact,
    boolean deliveryAvailable,
    BigDecimal rating,
    String openingHoursText,
    StorePriceLevel averagePriceLevel,
    BigDecimal latitude,
    BigDecimal longitude,
    int rank,
    String reason
) {
}
