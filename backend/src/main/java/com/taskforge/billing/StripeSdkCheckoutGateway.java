package com.taskforge.billing;

import com.stripe.StripeClient;
import com.stripe.exception.StripeException;
import com.stripe.model.checkout.Session;
import com.stripe.param.checkout.SessionCreateParams;
import com.taskforge.common.exception.PaymentProviderException;
import com.taskforge.config.StripeProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Real Stripe implementation of {@link StripeCheckoutGateway} (test mode with sk_test_ keys).
 *
 * <p><b>Why {@code subscription_data.metadata} and not session metadata?</b>
 * Webhooks for the subscription (created / updated / deleted) carry the SUBSCRIPTION
 * object. Metadata set on the checkout session stays on the session and is not copied to
 * the subscription — the webhook would arrive with no idea which tenant paid. Putting
 * tenant_id and plan_name on the subscription itself means every later event carries them.
 *
 * <p>Prices are sent inline ({@code price_data}), so no products or prices have to be
 * created in the Stripe dashboard first; amounts always match the plans table.
 */
@Component
@Slf4j
public class StripeSdkCheckoutGateway implements StripeCheckoutGateway {

    static final String META_TENANT_ID = "tenant_id";
    static final String META_PLAN_NAME = "plan_name";

    private final StripeClient client;
    private final StripeProperties props;

    public StripeSdkCheckoutGateway(StripeProperties props) {
        this.props = props;
        this.client = new StripeClient(props.getSecretKey());
    }

    @Override
    public String createSubscriptionCheckout(String planName, int priceCents, UUID tenantId) {
        SessionCreateParams params = SessionCreateParams.builder()
                .setMode(SessionCreateParams.Mode.SUBSCRIPTION)
                .setSuccessUrl(props.getSuccessUrl() + "?session_id={CHECKOUT_SESSION_ID}")
                .setCancelUrl(props.getCancelUrl())
                .setClientReferenceId(tenantId.toString())
                .addLineItem(SessionCreateParams.LineItem.builder()
                        .setQuantity(1L)
                        .setPriceData(SessionCreateParams.LineItem.PriceData.builder()
                                .setCurrency("usd")
                                .setUnitAmount((long) priceCents)
                                .setRecurring(SessionCreateParams.LineItem.PriceData.Recurring.builder()
                                        .setInterval(SessionCreateParams.LineItem.PriceData.Recurring.Interval.MONTH)
                                        .build())
                                .setProductData(SessionCreateParams.LineItem.PriceData.ProductData.builder()
                                        .setName("TaskForge " + planName)
                                        .build())
                                .build())
                        .build())
                .setSubscriptionData(SessionCreateParams.SubscriptionData.builder()
                        .putMetadata(META_TENANT_ID, tenantId.toString())
                        .putMetadata(META_PLAN_NAME, planName)
                        .build())
                .build();

        try {
            Session session = client.checkout().sessions().create(params);
            log.info("Stripe checkout session {} created for tenant {} plan {}", session.getId(), tenantId, planName);
            return session.getUrl();
        } catch (StripeException e) {
            throw new PaymentProviderException("Stripe could not create a checkout session: " + e.getMessage(), e);
        }
    }
}
