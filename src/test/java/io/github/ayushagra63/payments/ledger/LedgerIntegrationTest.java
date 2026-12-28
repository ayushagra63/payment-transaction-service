package io.github.ayushagra63.payments.ledger;

import com.jayway.jsonpath.JsonPath;
import io.github.ayushagra63.payments.TestcontainersConfiguration;
import io.github.ayushagra63.payments.common.Money;
import io.github.ayushagra63.payments.ledger.LedgerStore.Discrepancy;
import io.github.ayushagra63.payments.payment.PaymentService;
import io.github.ayushagra63.payments.payment.api.CurrentMerchant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class LedgerIntegrationTest {

    private static final String APPROVE = "4242424242424242";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    Ledger ledger;

    @Autowired
    LedgerReconciler reconciler;

    @Autowired
    PaymentService service;

    @Autowired
    CurrentMerchant merchant;

    // ---- what gets posted ---------------------------------------------------------------------

    @Test
    void captureAndRefundsPostBalancedEntriesLinkedToTheirEvents() throws Exception {
        String id = idOf(createPayment(APPROVE, 10_000, false));
        capture(id, 8_000).andExpect(status().isOk());
        refund(id, 3_000).andExpect(status().isCreated());

        mvc.perform(get("/v1/payments/{id}/ledger", id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].description").value("capture"))
                .andExpect(jsonPath("$[0].postings[0].account").value("acquirer_receivable"))
                .andExpect(jsonPath("$[0].postings[0].direction").value("debit"))
                .andExpect(jsonPath("$[0].postings[0].amount.value").value(8_000))
                .andExpect(jsonPath("$[0].postings[1].account").value("merchant_payable"))
                .andExpect(jsonPath("$[0].postings[1].direction").value("credit"))
                .andExpect(jsonPath("$[1].description").value("refund"))
                .andExpect(jsonPath("$[1].postings[0].account").value("merchant_payable"))
                .andExpect(jsonPath("$[1].postings[0].direction").value("debit"))
                .andExpect(jsonPath("$[1].postings[0].amount.value").value(3_000));

        List<String> eventTypes = jdbc.queryForList("""
                select ev.type from ledger_entries le join payment_events ev on ev.id = le.event_id
                where le.payment_id = ? order by le.created_at""", String.class, UUID.fromString(id));
        assertThat(eventTypes).containsExactly("CAPTURED", "REFUNDED");
    }

    @Test
    void autoCaptureAlsoPosts() throws Exception {
        String id = idOf(createPayment(APPROVE, 4_200, true));

        assertThat(ledger.entriesFor(UUID.fromString(id))).singleElement()
                .satisfies(e -> assertThat(e.description()).isEqualTo("capture"));
    }

    @Test
    void nothingIsPostedWhenNoMoneyMoves() throws Exception {
        String authorizedOnly = idOf(createPayment(APPROVE, 1_000, false));
        String voided = idOf(createPayment(APPROVE, 1_000, false));
        mvc.perform(post("/v1/payments/{id}/void", voided)).andExpect(status().isOk());
        String declined = idOf(createPayment("4000000000009995", 1_000, false));
        String failed = idOf(createPayment("4000000000000119", 1_000, false));

        for (String id : List.of(authorizedOnly, voided, declined, failed)) {
            assertThat(ledger.entriesFor(UUID.fromString(id))).as("ledger of %s", id).isEmpty();
        }
    }

    @Test
    void balancesMoveByWhatWasCapturedMinusWhatWasRefunded() throws Exception {
        long payableBefore = balance("merchant_payable");
        long receivableBefore = balance("acquirer_receivable");

        String id = idOf(createPayment(APPROVE, 2_500, true));
        refund(id, 1_000).andExpect(status().isCreated());

        assertThat(balance("merchant_payable") - payableBefore).isEqualTo(1_500);
        assertThat(balance("acquirer_receivable") - receivableBefore).isEqualTo(1_500);
    }

    @Test
    void ledgerOfAnUnknownPaymentIsNotFound() throws Exception {
        mvc.perform(get("/v1/payments/{id}/ledger", UUID.randomUUID()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("payment_not_found"));
    }

    // ---- same transaction as the payment change -----------------------------------------------

    @Test
    void ledgerEntryRollsBackWithTheCaptureItBelongsTo() throws Exception {
        UUID id = UUID.fromString(idOf(createPayment(APPROVE, 1_000, false)));

        tx.executeWithoutResult(status -> {
            service.capture(merchant.id(), id, null);   // joins this transaction
            assertThat(ledger.entriesFor(id)).hasSize(1);
            status.setRollbackOnly();
        });

        assertThat(service.get(merchant.id(), id).getStatus().name()).isEqualTo("AUTHORIZED");
        assertThat(ledger.entriesFor(id)).isEmpty();
    }

    @Test
    void ledgerRefusesToWriteOutsideATransaction() {
        assertThatThrownBy(() -> ledger.recordCapture(UUID.randomUUID(), UUID.randomUUID(), "mch_x",
                Money.of(100, "USD"), Instant.now()))
                .isInstanceOf(IllegalTransactionStateException.class);
    }

    // ---- database guards ----------------------------------------------------------------------

    @Test
    void databaseRejectsAnUnbalancedEntryAtCommit() throws Exception {
        UUID paymentId = UUID.fromString(idOf(createPayment(APPROVE, 1_000, false)));
        UUID eventId = authorizedEventOf(paymentId);   // has no ledger entry of its own
        UUID entryId = UUID.randomUUID();

        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            insertEntry(entryId, eventId, paymentId);
            insertPosting(entryId, "acquirer_receivable", "D", 1_000);
            insertPosting(entryId, "merchant_payable", "C", 999);
        })).rootCause().hasMessageContaining(rootMessageStart(entryId) + "postings=2, currencies=1, debits minus credits=1)");

        assertThat(jdbc.queryForObject("select count(*) from ledger_entries where id = ?", Integer.class, entryId))
                .isZero();
    }

    @Test
    void databaseRejectsAnEntryWithoutPostings() throws Exception {
        UUID paymentId = UUID.fromString(idOf(createPayment(APPROVE, 1_000, false)));
        UUID entryId = UUID.randomUUID();

        assertThatThrownBy(() -> tx.executeWithoutResult(status ->
                insertEntry(entryId, authorizedEventOf(paymentId), paymentId)))
                .rootCause().hasMessageContaining(rootMessageStart(entryId) + "postings=0, currencies=0, debits minus credits=0)");
    }

    @Test
    void databaseRejectsMixedCurrencies() throws Exception {
        UUID paymentId = UUID.fromString(idOf(createPayment(APPROVE, 1_000, false)));
        UUID entryId = UUID.randomUUID();

        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            insertEntry(entryId, authorizedEventOf(paymentId), paymentId);
            jdbc.update("insert into ledger_postings (entry_id, account, direction, amount_minor, currency) "
                    + "values (?, 'acquirer_receivable', 'D', 1000, 'USD')", entryId);
            jdbc.update("insert into ledger_postings (entry_id, account, direction, amount_minor, currency) "
                    + "values (?, 'merchant_payable', 'C', 1000, 'EUR')", entryId);
        })).rootCause().hasMessageContaining("currencies=2");
    }

    @Test
    void ledgerIsAppendOnly() throws Exception {
        UUID paymentId = UUID.fromString(idOf(createPayment(APPROVE, 1_000, true)));

        assertThatThrownBy(() -> jdbc.update("""
                update ledger_postings set amount_minor = 1
                where entry_id in (select id from ledger_entries where payment_id = ?)""", paymentId))
                .rootCause().hasMessageContaining("ledger_postings is append-only: UPDATE is not allowed");
        assertThatThrownBy(() -> jdbc.update("delete from ledger_entries where payment_id = ?", paymentId))
                .rootCause().hasMessageContaining("ledger_entries is append-only: DELETE is not allowed");
        assertThatThrownBy(() -> jdbc.execute("truncate ledger_postings, ledger_entries"))
                .rootCause().hasMessageContaining("is append-only: TRUNCATE is not allowed");

        assertThat(ledger.entriesFor(paymentId)).singleElement()
                .satisfies(e -> assertThat(e.postings().getFirst().amount().minorUnits()).isEqualTo(1_000));
    }

    // ---- reconciliation -----------------------------------------------------------------------

    @Test
    void reconciliationFindsAPaymentWhoseAmountsNoLongerMatchItsLedger() throws Exception {
        UUID healthy = UUID.fromString(idOf(createPayment(APPROVE, 5_000, true)));
        UUID tampered = UUID.fromString(idOf(createPayment(APPROVE, 5_000, true)));
        refund(tampered.toString(), 2_000).andExpect(status().isCreated());

        assertThat(mismatchesAmong(healthy, tampered)).isEmpty();

        // Someone "fixes" the payment row by hand, bypassing the service and the ledger.
        jdbc.update("update payments set refunded_minor = 2500 where id = ?", tampered);

        assertThat(mismatchesAmong(healthy, tampered))
                .containsExactly(new Discrepancy(tampered, "USD", 2_500, 3_000));
    }

    @Test
    void reconciliationFindsACaptureThatNeverReachedTheLedger() throws Exception {
        UUID id = UUID.fromString(idOf(createPayment(APPROVE, 7_000, false)));
        jdbc.update("update payments set captured_minor = 7000, status = 'CAPTURED' where id = ?", id);

        assertThat(mismatchesAmong(id)).containsExactly(new Discrepancy(id, "USD", 7_000, 0));
    }

    // ---- helpers ------------------------------------------------------------------------------

    private List<Discrepancy> mismatchesAmong(UUID... ids) {
        List<UUID> wanted = List.of(ids);
        return reconciler.reconcile(Duration.ofHours(1)).stream().filter(d -> wanted.contains(d.paymentId())).toList();
    }

    private long balance(String account) throws Exception {
        String json = mvc.perform(get("/v1/ledger/balances")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        List<Number> values = JsonPath.read(json, "$[?(@.account == '" + account + "' && @.currency == 'USD')].balance");
        return values.isEmpty() ? 0 : values.getFirst().longValue();
    }

    private UUID authorizedEventOf(UUID paymentId) {
        return jdbc.queryForObject("select id from payment_events where payment_id = ? and type = 'AUTHORIZED'",
                UUID.class, paymentId);
    }

    private void insertEntry(UUID entryId, UUID eventId, UUID paymentId) {
        jdbc.update("""
                insert into ledger_entries (id, event_id, payment_id, merchant_id, description, created_at)
                values (?, ?, ?, 'mch_demo', 'manual', now())""", entryId, eventId, paymentId);
    }

    private void insertPosting(UUID entryId, String account, String direction, long amount) {
        jdbc.update("insert into ledger_postings (entry_id, account, direction, amount_minor, currency) "
                + "values (?, ?, ?, ?, 'USD')", entryId, account, direction, amount);
    }

    private static String rootMessageStart(UUID entryId) {
        return "ledger entry " + entryId + " is unbalanced (";
    }

    private ResultActions createPayment(String cardNumber, long amount, boolean capture) throws Exception {
        return mvc.perform(post("/v1/payments").contentType(MediaType.APPLICATION_JSON).content("""
                {"amount":{"value":%d,"currency":"USD"},
                 "card":{"number":"%s","expMonth":12,"expYear":2031,"cvc":"123"},
                 "capture":%s}""".formatted(amount, cardNumber, capture)));
    }

    private ResultActions capture(String id, long amount) throws Exception {
        return mvc.perform(post("/v1/payments/{id}/capture", id).contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\":{\"value\":%d,\"currency\":\"USD\"}}".formatted(amount)));
    }

    private ResultActions refund(String id, long amount) throws Exception {
        return mvc.perform(post("/v1/payments/{id}/refunds", id).contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\":{\"value\":%d,\"currency\":\"USD\"}}".formatted(amount)));
    }

    private String idOf(ResultActions result) throws Exception {
        String json = result.andReturn().getResponse().getContentAsString();
        return JsonPath.read(json, "$.id");
    }
}
