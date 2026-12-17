package com.example.demo.model.state;

public class AccountState {
    private final String accountId;
    private final String customerId;
    private long ledgerBalance;
    private long reservedHoldBalance;

    public AccountState(String accountId, String customerId, long openingBalance) {
        this.accountId = accountId;
        this.customerId = customerId;
        this.ledgerBalance = openingBalance;
        this.reservedHoldBalance = 0L;
    }

    public String getAccountId() {
        return accountId;
    }

    public String getCustomerId() {
        return customerId;
    }

    public long getLedgerBalance() {
        return ledgerBalance;
    }

    public long getReservedHoldBalance() {
        return reservedHoldBalance;
    }

    public long getAvailableBalance() {
        return ledgerBalance - reservedHoldBalance;
    }

    public void credit(long amount) {
        this.ledgerBalance += amount;
    }

    public void debit(long amount) {
        this.ledgerBalance -= amount;
    }

    public void reserveHold(long amount) {
        this.reservedHoldBalance += amount;
    }

    public void releaseHold(long amount) {
        this.reservedHoldBalance -= amount;
    }

    public void captureHold(long amount) {
        this.reservedHoldBalance -= amount;
        this.ledgerBalance -= amount;
    }
}
