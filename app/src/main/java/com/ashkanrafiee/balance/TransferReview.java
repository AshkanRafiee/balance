package com.ashkanrafiee.balance;

/** A display-only link to the original, unadjusted movement on the other account. */
record TransferReview(Transaction other, Status status) {
    enum Status { POSSIBLE, AUTOMATIC, CONFIRMED, REJECTED }
}
