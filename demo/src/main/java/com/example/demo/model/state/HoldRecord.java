package com.example.demo.model.state;

public class HoldRecord {
    public enum Status {
        OPEN,
        RESOLVED_FRAUD,
        RESOLVED_LEGIT
    }

    private final int seq;
    private final String eventType;
    private final String senderAccountId;
    private final long amount;
    private final String rail;
    private final String counterpartyAccountId;
    private Status status;

    public HoldRecord(
            int seq,
            String eventType,
            String senderAccountId,
            long amount,
            String rail,
            String counterpartyAccountId
    ) {
        this.seq = seq;
        this.eventType = eventType;
        this.senderAccountId = senderAccountId;
        this.amount = amount;
        this.rail = rail;
        this.counterpartyAccountId = counterpartyAccountId;
        this.status = Status.OPEN;
    }

    public int getSeq() {
        return seq;
    }

    public String getEventType() {
        return eventType;
    }

    public String getSenderAccountId() {
        return senderAccountId;
    }

    public long getAmount() {
        return amount;
    }

    public String getRail() {
        return rail;
    }

    public String getCounterpartyAccountId() {
        return counterpartyAccountId;
    }

    public Status getStatus() {
        return status;
    }

    public void setStatus(Status status) {
        this.status = status;
    }
}
