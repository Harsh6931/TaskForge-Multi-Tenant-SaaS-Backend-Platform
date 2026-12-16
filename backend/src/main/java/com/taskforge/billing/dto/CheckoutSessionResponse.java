package com.taskforge.billing.dto;

/** Stripe-hosted payment page — the frontend redirects the browser here. */
public record CheckoutSessionResponse(String checkoutUrl) {}
