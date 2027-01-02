package io.github.ayushagra63.payments.fraud;

/**
 * What this merchant has seen of a card before the payment being scored (which is never counted itself).
 *
 * @param firstSeen        no earlier payment with this card at this merchant in the look-back window
 * @param attemptsLastHour earlier payments with this card in the last hour, any outcome
 * @param declinesLast24h  earlier payments with this card declined in the last 24 hours
 */
public record CardHistory(boolean firstSeen, int attemptsLastHour, int declinesLast24h) {

    public CardHistory {
        if (attemptsLastHour < 0 || declinesLast24h < 0) {
            throw new IllegalArgumentException("counts must not be negative");
        }
        // Both windows sit inside the look-back window, so a first-seen card cannot have any history.
        if (firstSeen && (attemptsLastHour > 0 || declinesLast24h > 0)) {
            throw new IllegalArgumentException("a first-seen card cannot have earlier attempts or declines");
        }
    }
}
