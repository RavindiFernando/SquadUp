package dev.squadup.wallet.ledger;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import dev.squadup.wallet.ledger.InsufficientFundsException.Shortfall;
import dev.squadup.wallet.ledger.LedgerRepository.LockedBalance;

/**
 * The only writer of ledger entries. Posts a balanced set of entries against an already recorded
 * transaction header, inside the caller's database transaction.
 *
 * <p>Order of work: lock the tracked balance rows (account-ID order), check every new balance,
 * then write entries and balances. If any member would go below zero, nothing is written and
 * {@link InsufficientFundsException} lists every shortfall.
 */
@Service
public class Ledger {

    private final LedgerRepository repository;

    public Ledger(LedgerRepository repository) {
        this.repository = repository;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void post(long transactionId, List<Entry> entries) {
        if (entries.size() < 2) {
            throw new IllegalArgumentException("A ledger transaction needs at least two entries");
        }
        long sum = entries.stream().mapToLong(Entry::amountCents).sum();
        if (sum != 0) {
            throw new IllegalArgumentException("Entries of transaction " + transactionId + " sum to " + sum + ", not zero");
        }

        Map<Long, Long> netByAccount = new LinkedHashMap<>();
        entries.forEach(e -> netByAccount.merge(e.accountId(), e.amountCents(), Long::sum));

        List<Shortfall> shortfalls = new ArrayList<>();
        Map<Long, Long> newBalances = new LinkedHashMap<>();
        for (LockedBalance locked : repository.lockBalances(netByAccount.keySet())) {
            long newBalance = locked.balanceCents() + locked.type().balanceDelta(netByAccount.get(locked.accountId()));
            if (newBalance < 0) {
                shortfalls.add(new Shortfall(locked.ownerId(), locked.type(), -newBalance));
            } else {
                newBalances.put(locked.accountId(), newBalance);
            }
        }
        if (!shortfalls.isEmpty()) {
            throw new InsufficientFundsException(shortfalls);
        }

        repository.insertEntries(transactionId, entries);
        newBalances.forEach(repository::setBalance);
    }
}
