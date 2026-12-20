package io.github.abiodundotdev.overdraft.ledger;

import java.util.UUID;

/**
 * Chart of accounts. Each credit line has three receivable accounts so principal, interest and fees can be
 * reported and repaid separately; the bank side has a settlement (cash) account and two income accounts.
 */
public final class Accounts {
    private Accounts() {}

    public static final String SETTLEMENT = "ASSET:SETTLEMENT";
    public static final String INTEREST_INCOME = "INCOME:INTEREST";
    public static final String FEE_INCOME = "INCOME:FEES";

    public static String principal(UUID line) { return "ASSET:LINE:" + line + ":PRINCIPAL"; }
    public static String interest(UUID line) { return "ASSET:LINE:" + line + ":INTEREST"; }
    public static String fees(UUID line) { return "ASSET:LINE:" + line + ":FEES"; }
}
