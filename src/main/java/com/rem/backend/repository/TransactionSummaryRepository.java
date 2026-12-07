package com.rem.backend.repository;

import com.rem.backend.dto.analytic.TransactionSummaryRow;
import com.rem.backend.enums.TransactionType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Repository
public class TransactionSummaryRepository {

    private static final String ACCOUNT_MOVEMENTS = """
            SELECT a.name AS account_name, 'DEBIT' AS transaction_type,
                   d.amount AS amount, d.comments AS comments, d.project_name AS project_name,
                   d.customer_name AS customer_name, d.unit_serial_no AS unit_serial_no,
                   d.created_by AS created_by, d.updated_by AS updated_by,
                   d.created_date AS created_date, d.updated_date AS updated_date,
                   a.id AS organization_account_id, NULL AS vendor_account_id,
                   NULL AS vendor_account_name,
                   CASE d.transaction_type WHEN 'DEBIT' THEN 'IN'
                        WHEN 'CREDIT' THEN 'OUT' ELSE 'UNKNOWN' END AS direction,
                   d.transaction_type AS account_transaction_type,
                   'ORGANIZATION_ACCOUNT_DETAIL' AS source, d.id AS source_id
            FROM organization_account_detail d
            JOIN organization_account a ON a.id = d.organization_acct_id
            WHERE a.organization_id = :organizationId
              AND d.created_date >= :startDate AND d.created_date < :endDate AND d.amount > 0
            """;

    private static final String VENDOR_CREDIT = """
            SELECT NULL AS account_name, 'CREDIT' AS transaction_type,
                   vp.credit_amount AS amount,
                   COALESCE(NULLIF(TRIM(vp.comments), ''), e.comments) AS comments,
                   COALESCE(p.name, e.project_name) AS project_name,
                   NULL AS customer_name, NULL AS unit_serial_no,
                   vp.created_by AS created_by, vp.updated_by AS updated_by,
                   vp.created_date AS created_date, vp.updated_date AS updated_date,
                   NULL AS organization_account_id, va.id AS vendor_account_id,
                   va.name AS vendor_account_name, 'NONE' AS direction,
                   NULL AS account_transaction_type, 'VENDOR_PAYMENT' AS source, vp.id AS source_id
            FROM vendor_payment vp
            JOIN vendor_account va ON va.id = vp.vendor_account_id
            LEFT JOIN project p ON p.project_id = vp.project_id
            LEFT JOIN expense e ON e.id = vp.expense_id AND vp.expense_id > 0
            WHERE va.organization_id = :organizationId
              AND vp.created_date >= :startDate AND vp.created_date < :endDate AND vp.credit_amount > 0
            """;

    private static final String UNASSIGNED_VENDOR_PAYMENT = """
            SELECT NULL AS account_name, 'DEBIT' AS transaction_type,
                   vp.amount_paid AS amount, vp.comments AS comments, NULL AS project_name,
                   NULL AS customer_name, NULL AS unit_serial_no,
                   vp.created_by AS created_by, vp.updated_by AS updated_by,
                   vp.created_date AS created_date, vp.updated_date AS updated_date,
                   NULL AS organization_account_id, va.id AS vendor_account_id,
                   va.name AS vendor_account_name, 'OUT' AS direction,
                   NULL AS account_transaction_type, 'VENDOR_PAYMENT' AS source, vp.id AS source_id
            FROM vendor_payment vp
            JOIN vendor_account va ON va.id = vp.vendor_account_id
            WHERE va.organization_id = :organizationId
              AND vp.created_date >= :startDate AND vp.created_date < :endDate AND vp.amount_paid > 0
              AND (vp.organization_account_id IS NULL OR vp.organization_account_id = 0)
            """;

    private static final Map<String, String> SORT_COLUMNS = Map.ofEntries(
            Map.entry("accountName", "account_name"),
            Map.entry("transactionType", "transaction_type"),
            Map.entry("amount", "amount"),
            Map.entry("comments", "comments"),
            Map.entry("projectName", "project_name"),
            Map.entry("customerName", "customer_name"),
            Map.entry("unitSerialNo", "unit_serial_no"),
            Map.entry("createdBy", "created_by"),
            Map.entry("updatedBy", "updated_by"),
            Map.entry("createdDate", "created_date"),
            Map.entry("updatedDate", "updated_date"),
            Map.entry("id", "source_id"),
            Map.entry("sourceId", "source_id"),
            Map.entry("organizationAccountId", "organization_account_id"),
            Map.entry("vendorAccountId", "vendor_account_id"),
            Map.entry("source", "source"),
            Map.entry("direction", "direction"),
            Map.entry("vendorAccountName", "vendor_account_name")
    );

    private static final RowMapper<TransactionSummaryRow> ROW_MAPPER = (rs, rowNum) -> {
        Timestamp created = rs.getTimestamp("created_date");
        Timestamp updated = rs.getTimestamp("updated_date");
        return new TransactionSummaryRow(
                rs.getString("account_name"), rs.getString("transaction_type"), rs.getDouble("amount"),
                rs.getString("comments"), rs.getString("project_name"), rs.getString("customer_name"),
                rs.getString("unit_serial_no"), rs.getString("created_by"), rs.getString("updated_by"),
                created == null ? null : created.toLocalDateTime(),
                updated == null ? null : updated.toLocalDateTime(),
                rs.getObject("organization_account_id", Long.class), rs.getObject("vendor_account_id", Long.class),
                rs.getString("vendor_account_name"), rs.getString("direction"),
                rs.getString("account_transaction_type"), rs.getString("source"), rs.getLong("source_id"));
    };

    private final NamedParameterJdbcTemplate jdbc;

    public TransactionSummaryRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Page<TransactionSummaryRow> findPage(long organizationId, Long accountId, TransactionType type,
                                                LocalDateTime start, LocalDateTime end, Pageable pageable) {
        String union = buildUnion(accountId, type);
        String order = orderBy(pageable.getSort());
        if (union == null) {
            return Page.empty(pageable);
        }
        MapSqlParameterSource parameters = parameters(organizationId, accountId, start, end);
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM (" + union + ") report", parameters, Long.class);
        parameters.addValue("limit", pageable.getPageSize()).addValue("offset", pageable.getOffset());
        List<TransactionSummaryRow> rows = jdbc.query(
                "SELECT * FROM (" + union + ") report" + order + " LIMIT :limit OFFSET :offset",
                parameters, ROW_MAPPER);
        return new PageImpl<>(rows, pageable, total);
    }

    public List<TransactionSummaryRow> findAll(long organizationId, Long accountId, TransactionType type,
                                               LocalDateTime start, LocalDateTime end, Sort sort) {
        String union = buildUnion(accountId, type);
        String order = orderBy(sort);
        if (union == null) {
            return List.of();
        }
        return jdbc.query("SELECT * FROM (" + union + ") report" + order,
                parameters(organizationId, accountId, start, end), ROW_MAPPER);
    }

    private static String buildUnion(Long accountId, TransactionType type) {
        List<String> queries = new ArrayList<>();
        if (type != TransactionType.CREDIT) {
            queries.add(ACCOUNT_MOVEMENTS + (accountId == null ? "" : " AND a.id = :accountId"));
            if (accountId == null) {
                queries.add(UNASSIGNED_VENDOR_PAYMENT);
            }
        }
        if (accountId == null && type != TransactionType.DEBIT) {
            queries.add(VENDOR_CREDIT);
        }
        return queries.isEmpty() ? null : String.join(" UNION ALL ", queries);
    }

    private static MapSqlParameterSource parameters(long organizationId, Long accountId,
                                                     LocalDateTime start, LocalDateTime end) {
        return new MapSqlParameterSource()
                .addValue("organizationId", organizationId)
                .addValue("accountId", accountId)
                .addValue("startDate", start)
                .addValue("endDate", end);
    }

    private static String orderBy(Sort sort) {
        List<String> columns = new ArrayList<>();
        for (Sort.Order order : sort) {
            String column = SORT_COLUMNS.get(order.getProperty());
            if (column == null) {
                throw new IllegalArgumentException("Unsupported transaction summary sort field: " + order.getProperty());
            }
            columns.add(column + (order.isAscending() ? " ASC" : " DESC"));
        }
        if (columns.isEmpty()) {
            columns.add("created_date DESC");
        }
        columns.add("source ASC");
        columns.add("source_id ASC");
        columns.add("transaction_type ASC");
        return " ORDER BY " + String.join(", ", columns);
    }
}
