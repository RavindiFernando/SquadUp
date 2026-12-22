package dev.squadup.wallet;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import dev.squadup.platform.security.JwtProperties;
import dev.squadup.platform.security.JwtSupport;
import dev.squadup.wallet.ledger.LedgerInvariantChecker;
import dev.squadup.wallet.wallet.WalletModels.MemberBalance;
import dev.squadup.wallet.wallet.WalletModels.TopupMethod;
import dev.squadup.wallet.wallet.WalletService;

/**
 * Base for tests against a real PostgreSQL. Each test uses fresh squad IDs instead of cleaning
 * tables (the ledger is append-only), and the ledger invariants are checked after every test.
 */
@SpringBootTest(properties = "squadup.jobs.enabled=false")
@Import(TestcontainersConfiguration.class)
public abstract class IntegrationTest {

    protected static final long RS = 100; // cents per rupee

    @Autowired
    protected WalletService wallet;
    @Autowired
    protected LedgerInvariantChecker invariants;
    @Autowired
    protected JdbcClient jdbc;
    @Autowired
    private JwtProperties jwt;

    @AfterEach
    void ledgerInvariantsHold() {
        assertThat(invariants.check().healthy()).as("ledger invariants: %s", invariants.check()).isTrue();
    }

    protected UUID newSquad(List<UUID> members) {
        UUID squadId = UUID.randomUUID();
        wallet.openWallet(squadId, members, members.getFirst());
        return squadId;
    }

    /** A signed JWT, as the Squad service would issue it. */
    protected String token(UUID userId, String... roles) {
        return JwtSupport.issue(JwtSupport.encoder(jwt.secret()), userId, "test user", List.of(roles), java.time.Duration.ofMinutes(5));
    }

    protected static List<UUID> people(int count) {
        List<UUID> people = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            people.add(UUID.randomUUID());
        }
        return people;
    }

    protected void topUp(UUID squadId, UUID memberId, long rupees) {
        topUp(squadId, memberId, rupees, TopupMethod.CARD);
    }

    protected void topUp(UUID squadId, UUID memberId, long rupees, TopupMethod method) {
        wallet.confirmTopup("pay_" + UUID.randomUUID(), squadId, memberId, method, rupees * RS);
    }

    protected MemberBalance balanceOf(UUID squadId, UUID memberId) {
        return wallet.view(squadId).members().stream().filter(m -> m.memberId().equals(memberId)).findFirst().orElseThrow();
    }

    /** Balance of a system account (gateway_clearing, refunds_pending, merchant:...), summed from its entries. */
    protected long systemBalance(String code, boolean asset) {
        long signedSum = jdbc.sql("""
                        SELECT coalesce(sum(e.amount_cents), 0) FROM ledger_entries e
                        JOIN ledger_accounts a ON a.id = e.account_id WHERE a.code = :code""")
                .param("code", code).query(Long.class).single();
        return asset ? signedSum : -signedSum;
    }
}
