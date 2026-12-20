package io.github.abiodundotdev.overdraft.cards;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Message from the card processor. AUTHORISE places a hold, CAPTURE settles it (amount optional, never above the
 * hold), RELEASE cancels it (reversal or timeout at the merchant).
 */
public record CardAuthorisation(String eventId, UUID lineId, String reference, Action action, BigDecimal amount, Integer ttlMinutes) {
    public enum Action { AUTHORISE, CAPTURE, RELEASE }
}
