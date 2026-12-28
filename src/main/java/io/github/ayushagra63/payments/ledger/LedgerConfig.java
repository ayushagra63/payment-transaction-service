package io.github.ayushagra63.payments.ledger;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

import java.time.Duration;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@EnableConfigurationProperties(LedgerConfig.LedgerProperties.class)
public class LedgerConfig {

    private static final Logger log = LoggerFactory.getLogger(LedgerConfig.class);

    /**
     * @param reconciliationLookback how far back each reconciliation run looks; longer than the interval so a
     *                               run that fails or is skipped is covered by the next one
     */
    @ConfigurationProperties("payments.ledger")
    public record LedgerProperties(Duration reconciliationLookback) {
        public LedgerProperties {
            if (reconciliationLookback == null || reconciliationLookback.isNegative() || reconciliationLookback.isZero()) {
                reconciliationLookback = Duration.ofHours(2);
            }
        }
    }

    @Bean
    ReconciliationJob ledgerReconciliationJob(LedgerReconciler reconciler, LedgerProperties props) {
        return new ReconciliationJob(reconciler, props);
    }

    static class ReconciliationJob {

        private final LedgerReconciler reconciler;
        private final LedgerProperties props;

        ReconciliationJob(LedgerReconciler reconciler, LedgerProperties props) {
            this.reconciler = reconciler;
            this.props = props;
        }

        @Scheduled(fixedDelayString = "${payments.ledger.reconciliation-interval:PT1H}",
                initialDelayString = "${payments.ledger.reconciliation-interval:PT1H}")
        void reconcile() {
            try {
                int mismatches = reconciler.reconcile(props.reconciliationLookback()).size();
                if (mismatches > 0) {
                    log.warn("Ledger reconciliation found {} mismatched payments", mismatches);
                }
            } catch (RuntimeException e) {
                log.warn("Ledger reconciliation failed: {}", e.toString());
            }
        }
    }
}
