package com.rem.backend.repository;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Set;

@Repository
public class RevenueCashFlowRepository {
    public record MonthlyAccountFlow(
            Long accountId, String accountName, int year, int month,
            BigDecimal received, BigDecimal paid, BigDecimal transferIn, BigDecimal transferOut,
            BigDecimal unknown, long transactionCount) {
    }

    public record AccountBalance(
            Long accountId, String accountName, BigDecimal currentBalance) {
    }

    public record Activity(
            Long id, Long accountId, String accountName, LocalDateTime createdDate, BigDecimal amount,
            String direction, boolean internalTransfer, String accountTransactionType, String transactionCategory,
            String comments, String projectName, String customerName, String unitSerialNo) {
    }

    private static final Set<String> DIRECTIONS = Set.of("ALL", "RECEIVED", "PAID", "TRANSFER", "UNKNOWN");

    // Both aggregate and activity queries use this classification to keep their semantics identical.
    private static final String MOVEMENTS = """
            SELECT d.id, a.id AS account_id, a.name AS account_name,
                   d.transaction_type, d.transaction_category, d.amount, d.comments,
                   d.project_name, d.customer_name, d.unit_serial_no, d.created_date,
                   CASE
                     WHEN d.amount <= 0 THEN 'UNKNOWN'
                     WHEN d.transaction_type = 'DEBIT'
                          AND d.comments LIKE 'Internal fund transfer from account %' THEN 'TRANSFER_IN'
                     WHEN d.transaction_type = 'CREDIT'
                          AND d.comments LIKE 'Internal fund transfer from account %' THEN 'TRANSFER_OUT'
                     WHEN d.transaction_type = 'DEBIT' THEN 'RECEIVED'
                     WHEN d.transaction_type = 'CREDIT' THEN 'PAID'
                     ELSE 'UNKNOWN'
                   END AS direction
            FROM organization_account_detail d
            JOIN organization_account a ON a.id = d.organization_acct_id
            WHERE a.organization_id = :organizationId
              AND d.created_date >= :startDate AND d.created_date < :endDate
            """;

    private final NamedParameterJdbcTemplate jdbc;

    public RevenueCashFlowRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<MonthlyAccountFlow> findMonthlyBreakdown(long organizationId, Long accountId,
                                                          LocalDateTime start, LocalDateTime end) {
        String query = """
                SELECT account_id, account_name, YEAR(created_date) AS flow_year,
                       MONTH(created_date) AS flow_month,
                       COALESCE(SUM(CASE WHEN direction = 'RECEIVED' THEN amount ELSE 0 END), 0) AS received,
                       COALESCE(SUM(CASE WHEN direction = 'PAID' THEN amount ELSE 0 END), 0) AS paid,
                       COALESCE(SUM(CASE WHEN direction = 'TRANSFER_IN' THEN amount ELSE 0 END), 0) AS transfer_in,
                       COALESCE(SUM(CASE WHEN direction = 'TRANSFER_OUT' THEN amount ELSE 0 END), 0) AS transfer_out,
                       COALESCE(SUM(CASE WHEN direction = 'UNKNOWN' THEN amount ELSE 0 END), 0) AS unknown,
                       COUNT(*) AS flow_count
                FROM (
                """ + movements(accountId) + """
                ) flow
                GROUP BY account_id, account_name, YEAR(created_date), MONTH(created_date)
                ORDER BY flow_year, flow_month, account_id
                """;
        return jdbc.query(query, parameters(organizationId, accountId, start, end), (rs, rowNum) ->
                new MonthlyAccountFlow(rs.getLong("account_id"), rs.getString("account_name"),
                        rs.getInt("flow_year"), rs.getInt("flow_month"),
                        rs.getBigDecimal("received"), rs.getBigDecimal("paid"), rs.getBigDecimal("transfer_in"),
                        rs.getBigDecimal("transfer_out"), rs.getBigDecimal("unknown"), rs.getLong("flow_count")));
    }

    public List<AccountBalance> findAccountBalances(long organizationId, Long accountId) {
        String query = """
                SELECT a.id, a.name, a.total_amount
                FROM organization_account a
                WHERE a.organization_id = :organizationId
                """ + (accountId == null ? "" : " AND a.id = :accountId")
                + " ORDER BY a.id";
        return jdbc.query(query, new MapSqlParameterSource()
                        .addValue("organizationId", organizationId).addValue("accountId", accountId),
                (rs, rowNum) -> new AccountBalance(rs.getLong("id"), rs.getString("name"),
                        rs.getBigDecimal("total_amount")));
    }

    /** Results always use createdDate descending, then id descending, regardless of pageable sort. */
    public Page<Activity> findPage(long organizationId, Long accountId,
                                   LocalDateTime start, LocalDateTime end,
                                   String direction, Pageable page) {
        if (direction == null || !DIRECTIONS.contains(direction.trim().toUpperCase(Locale.ROOT))) {
            throw new IllegalArgumentException("Unsupported cash flow direction: " + direction);
        }
        if (page == null || page.isUnpaged()) {
            throw new IllegalArgumentException("A paged Pageable is required");
        }
        String normalizedDirection = direction.trim().toUpperCase(Locale.ROOT);
        String filter = switch (normalizedDirection) {
            case "ALL" -> "";
            case "TRANSFER" -> " WHERE direction IN ('TRANSFER_IN', 'TRANSFER_OUT')";
            default -> " WHERE direction = :direction";
        };
        String source = " FROM (" + movements(accountId) + ") flow" + filter;
        MapSqlParameterSource params = parameters(organizationId, accountId, start, end)
                .addValue("direction", normalizedDirection);
        Long count = jdbc.queryForObject("SELECT COUNT(*)" + source, params, Long.class);
        params.addValue("limit", page.getPageSize()).addValue("offset", page.getOffset());
        List<Activity> rows = jdbc.query("SELECT *" + source
                        + " ORDER BY created_date DESC, id DESC LIMIT :limit OFFSET :offset",
                params, (rs, rowNum) -> {
                    String rowDirection = rs.getString("direction");
                    return new Activity(rs.getLong("id"), rs.getLong("account_id"), rs.getString("account_name"),
                            toLocalDateTime(rs.getTimestamp("created_date")), rs.getBigDecimal("amount"),
                            rowDirection, "TRANSFER_IN".equals(rowDirection) || "TRANSFER_OUT".equals(rowDirection),
                            rs.getString("transaction_type"), rs.getString("transaction_category"),
                            rs.getString("comments"), rs.getString("project_name"), rs.getString("customer_name"),
                            rs.getString("unit_serial_no"));
                });
        return new PageImpl<>(rows, page, count == null ? 0 : count);
    }

    private static String movements(Long accountId) {
        return MOVEMENTS + (accountId == null ? "" : " AND a.id = :accountId\n");
    }

    private static MapSqlParameterSource parameters(long organizationId, Long accountId,
                                                     LocalDateTime start, LocalDateTime end) {
        return new MapSqlParameterSource().addValue("organizationId", organizationId)
                .addValue("accountId", accountId).addValue("startDate", start).addValue("endDate", end);
    }

    private static LocalDateTime toLocalDateTime(Timestamp value) {
        return value == null ? null : value.toLocalDateTime();
    }
}
