package com.ekart.platform;

public final class KafkaTopics {
    public static final String ORDER_PLACED = "ekart.order-placed.v1";
    public static final String INVENTORY_RESERVED = "ekart.inventory-reserved.v1";
    public static final String INVENTORY_REJECTED = "ekart.inventory-rejected.v1";
    public static final String INVENTORY_RELEASE_REQUESTED = "ekart.inventory-release-requested.v1";
    public static final String INVENTORY_RELEASED = "ekart.inventory-released.v1";
    public static final String PAYMENT_AUTHORIZED = "ekart.payment-authorized.v1";
    public static final String PAYMENT_DECLINED = "ekart.payment-declined.v1";
    public static final String PAYMENT_AUTHORIZATION_REQUESTED = "ekart.payment-authorization-requested.v1";
    public static final String ORDER_COMPLETED = "ekart.order-completed.v1";
    public static final String ORDER_FAILED = "ekart.order-failed.v1";

    private KafkaTopics() {
    }
}
