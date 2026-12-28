package io.github.ayushagra63.payments.payment.api;

import io.github.ayushagra63.payments.payment.PaymentService;
import io.github.ayushagra63.payments.payment.PaymentService.AuthorizeCommand;
import io.github.ayushagra63.payments.payment.api.PaymentDtos.CaptureRequest;
import io.github.ayushagra63.payments.payment.api.PaymentDtos.CreatePaymentRequest;
import io.github.ayushagra63.payments.payment.api.PaymentDtos.PaymentEventResponse;
import io.github.ayushagra63.payments.payment.api.PaymentDtos.PaymentResponse;
import io.github.ayushagra63.payments.payment.api.PaymentDtos.RefundRequest;
import io.github.ayushagra63.payments.payment.api.PaymentDtos.RefundResponse;
import io.github.ayushagra63.payments.payment.card.CardData;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.time.Clock;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/v1/payments")
public class PaymentController {

    private final PaymentService service;
    private final CurrentMerchant merchant;
    private final Clock clock;

    public PaymentController(PaymentService service, CurrentMerchant merchant, Clock clock) {
        this.service = service;
        this.merchant = merchant;
        this.clock = clock;
    }

    /**
     * Authorizes a card payment (and captures it immediately when {@code capture=true}).
     * A decline is a normal business outcome, so it is still {@code 201 Created} with status DECLINED.
     */
    @PostMapping
    public ResponseEntity<PaymentResponse> create(@Valid @RequestBody CreatePaymentRequest request) {
        var card = request.card();
        CardData cardData = CardData.of(card.number(), card.expMonth(), card.expYear(), card.cvc(), clock);
        var payment = service.authorize(new AuthorizeCommand(
                merchant.id(),
                request.reference(),
                request.amount().toMoney(),
                cardData,
                Boolean.TRUE.equals(request.capture())));
        var location = ServletUriComponentsBuilder.fromCurrentRequest()
                .path("/{id}").buildAndExpand(payment.getId()).toUri();
        return ResponseEntity.created(location).body(PaymentResponse.from(payment));
    }

    @GetMapping("/{id}")
    public PaymentResponse get(@PathVariable UUID id) {
        return PaymentResponse.from(service.get(merchant.id(), id));
    }

    @PostMapping("/{id}/capture")
    public PaymentResponse capture(@PathVariable UUID id, @Valid @RequestBody(required = false) CaptureRequest request) {
        var amount = request == null || request.amount() == null ? null : request.amount().toMoney();
        return PaymentResponse.from(service.capture(merchant.id(), id, amount));
    }

    @PostMapping("/{id}/void")
    public PaymentResponse voidAuthorization(@PathVariable UUID id) {
        return PaymentResponse.from(service.voidAuthorization(merchant.id(), id));
    }

    @PostMapping("/{id}/refunds")
    public ResponseEntity<RefundResponse> refund(@PathVariable UUID id,
                                                 @Valid @RequestBody(required = false) RefundRequest request) {
        var amount = request == null || request.amount() == null ? null : request.amount().toMoney();
        var reason = request == null ? null : request.reason();
        var result = service.refund(merchant.id(), id, amount, reason);
        return ResponseEntity.status(201)
                .body(RefundResponse.from(result.refund(), result.payment().getStatus().name()));
    }

    @GetMapping("/{id}/refunds")
    public List<RefundResponse> refunds(@PathVariable UUID id) {
        var status = service.get(merchant.id(), id).getStatus().name();
        return service.refundsOf(merchant.id(), id).stream().map(r -> RefundResponse.from(r, status)).toList();
    }

    /** Full audit trail of the payment, oldest first. */
    @GetMapping("/{id}/events")
    public List<PaymentEventResponse> events(@PathVariable UUID id) {
        return service.history(merchant.id(), id).stream().map(PaymentEventResponse::from).toList();
    }
}
