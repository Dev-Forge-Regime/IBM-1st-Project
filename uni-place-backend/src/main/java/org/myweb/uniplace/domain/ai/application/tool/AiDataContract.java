package org.myweb.uniplace.domain.ai.application.tool;

import java.util.Map;
import java.util.Set;

/**
 * What the AI's generated SQL may read, table by table, for each kind of caller. This is the contract between the
 * AI service and the database: the AI writes SQL against table names, and {@link AiSqlRewriter} replaces every table
 * it reads with what this contract allows before the query runs.
 *
 * <ul>
 *   <li>{@link Audience#PUBLIC} (query_database): open tables as stored, a few tables through a projection without
 *       personal or secret columns, and no personal tables (the caller is told to sign in).</li>
 *   <li>{@link Audience#USER} (query_my_data): the public view, and the personal tables restricted to the signed-in
 *       user's rows. The restriction is part of the table the query reads, so no condition the SQL adds or leaves out
 *       can reach other users' rows.</li>
 *   <li>{@link Audience#ADMIN} (query_database_admin): every table of the application schema, except the secret
 *       tables and the secret columns.</li>
 * </ul>
 *
 * Projections name their columns, so a migration that drops or renames one fails
 * {@code AiDataContractMySqlTest} instead of breaking the AI at run time.
 */
public final class AiDataContract {

    public enum Audience { PUBLIC, USER, ADMIN }

    /** Replaced by the signed-in user's id, as an escaped SQL string literal. */
    static final String USER_ID = "{userId}";
    private static final String ORDER_COLUMNS =
        "SELECT order_id, user_id, order_st, total_price, payment_id, order_created_at FROM orders";

    private static final String PAYMENT_COLUMNS =
        "SELECT payment_id, user_id, service_goods_id, target_type, target_id, currency, total_price, captured_price,"
            + " payment_method_id, provider, tax_scope_price, tax_ex_scope_price, tax_free_price, payment_st,"
            + " paid_at, created_at, approval_requested_at FROM payment";

    /** Credentials, biometrics, login tokens and internal request receipts. */
    static final Set<String> SECRET_TABLES = Set.of(
        "face_descriptor", "face_match_token", "refresh_tokens", "password_reset_tokens", "social_accounts",
        "complaint_notification_queue", "space_reservation_requests", "tour_reservation_requests", "tour_credential_attempts", "tour_contact_booking_locks"
    );

    /** Public listings without personal columns, read as stored by public and signed-in queries. */
    static final Set<String> OPEN_TABLES = Set.of(
        "rooms", "common_space", "notice", "faq", "company_info", "product_building_stock",
        "service_goods", "product", "banner", "affiliate"
    );

    // Keep generated SQL and the structured review lookup on the same public fields and live counts.
    public static final String PUBLIC_REVIEWS = """
        SELECT r.review_id, r.room_id, r.rating, r.review_title, r.review_ctnt, r.created_at, r.updated_at,
               r.code, r.file_ck, r.reply_ck, r.read_count,
               (SELECT COUNT(*) FROM review_likes l WHERE l.review_id = r.review_id) AS like_count
          FROM reviews r
        """;

    /** Tables public and signed-in queries read without their personal or secret columns. */
    static final Map<String, String> PUBLIC_PROJECTIONS = Map.of(
        "building", "SELECT building_id, building_nm, building_addr, building_desc, land_category, build_size,"
            + " building_usage, exist_elv, parking_capacity, created_at, updated_at, delete_yn FROM building",
        "room_reservation", "SELECT tour_id, building_id, room_id, tour_start_at, tour_end_at, tour_st, created_at,"
            + " updated_at FROM room_reservation",
        "space_reservations", "SELECT reservation_id, building_id, space_id, sr_start_at, sr_end_at, sr_st"
            + " FROM space_reservations",
        "reviews", PUBLIC_REVIEWS,
        "board", "SELECT board_id, board_title, CASE WHEN anonymity = 'Y' THEN NULL ELSE user_id END AS user_id,"
            + " board_ctnt, created_at, updated_at, read_count, code, anonymity, importance, imp_end_at, file_ck,"
            + " reply_ck FROM board",
        "reply", "SELECT reply_id, board_id, reply_ctnt, created_at, updated_at, parent_id, reply_lev, reply_seq,"
            + " anonymity FROM reply",
        "board_likes", "SELECT board_id FROM board_likes",
        "reply_likes", "SELECT reply_id FROM reply_likes"
    );

    /** Personal tables, restricted to the signed-in user's rows. They take precedence over the public projections. */
    static final Map<String, String> USER_SCOPES = Map.of(
        "users", "SELECT user_id, user_nm, user_nickname, user_email, user_birth, user_tel, user_role, created_at,"
            + " updated_at, last_login_at, first_sign, user_st, delete_yn FROM users WHERE user_id = " + USER_ID,
        "contract", "SELECT contract_id, user_id, room_id, contract_start, contract_end, deposit, rent_price,"
            + " manage_fee, payment_day, contract_st, sign_at, movein_at, created_at, updated_at, rent_type, lessor_nm,"
            + " lessor_tel, lessor_addr, lessor_sign_file_id, contract_pdf_file_id FROM contract WHERE user_id = "
            + USER_ID,
        "complain", "SELECT comp_id, comp_title, user_id, comp_ctnt, created_at, updated_at, comp_st, code,"
            + " file_ck, reply_ck, reply_ctnt FROM complain WHERE user_id = " + USER_ID,
        "payment", PAYMENT_COLUMNS + " WHERE user_id = " + USER_ID,
        "qna", "SELECT * FROM qna WHERE user_id = " + USER_ID,
        "orders", ORDER_COLUMNS + " WHERE user_id = " + USER_ID,
        "order_items", "SELECT order_item_id, order_id, prod_id, building_id, order_quantity, order_price"
            + " FROM order_items WHERE order_id IN (SELECT order_id FROM orders WHERE user_id = " + USER_ID + ")",
        "space_reservations", "SELECT * FROM space_reservations WHERE user_id = " + USER_ID,
        "monthly_charge", "SELECT * FROM monthly_charge WHERE contract_id IN"
            + " (SELECT contract_id FROM contract WHERE user_id = " + USER_ID + ")"
    );

    private static final String PRIVATE_NOTICES =
        "'COMP_NEW', 'COMP_URGENT', 'COMP_REPLIED', 'QNA_NEW', 'QNA_ANSWERED', 'PAY_FAIL', 'PAY_BATCH_FAIL'";

    /** Tables administrators read without their secret columns (password hash, resident registration numbers). */
    static final Map<String, String> ADMIN_PROJECTIONS = Map.of(
        "orders", ORDER_COLUMNS,
        "payment", PAYMENT_COLUMNS,
        "payment_intent", "SELECT payment_intent_id, payment_id, provider, intent_st, created_at, updated_at FROM payment_intent",
        "payment_refund", "SELECT refund_id, payment_id, refund_price, refund_st, completed_at, gateway_confirmed_at FROM payment_refund",
        "users", "SELECT user_id, user_nm, user_nickname, user_email, user_birth, user_tel, user_role, created_at,"
            + " updated_at, last_login_at, first_sign, user_st, delete_yn FROM users",
        "contract", "SELECT contract_id, user_id, room_id, contract_start, contract_end, deposit, rent_price,"
            + " manage_fee, payment_day, contract_st, sign_at, movein_at, created_at, updated_at, rent_type, lessor_nm,"
            + " lessor_tel, lessor_addr, lessor_sign_file_id, contract_pdf_file_id FROM contract",
        "building", "SELECT building_id, building_nm, building_addr, building_desc, land_category, build_size,"
            + " building_usage, exist_elv, parking_capacity, building_lessor_nm, building_lessor_tel,"
            + " building_lessor_addr, created_at, updated_at, delete_yn FROM building",
        "room_reservation", PUBLIC_PROJECTIONS.get("room_reservation"),
        "notification", "SELECT notification_id, receiver_id, code,"
            + " CASE WHEN code IN ('BRD_REPLY', 'BRD_REREPLY', " + PRIVATE_NOTICES + ") THEN NULL ELSE sender_id END AS sender_id,"
            + " CASE WHEN target = 'tour' OR code IN (" + PRIVATE_NOTICES + ") THEN NULL ELSE message END AS message,"
            + " created_at, is_read, is_read_at, target_id, target, url_path FROM notification"
    );

    private AiDataContract() {
    }

    /**
     * What the query reads in place of {@code table}: {@code null} to read the table as stored, otherwise a SELECT
     * statement to read as a derived table.
     *
     * @throws AiAuthRequiredException when a public caller reads a personal table
     * @throws IllegalArgumentException when the caller may not read the table at all
     */
    static String readFor(String table, Audience audience, String userId) {
        if (SECRET_TABLES.contains(table)) {
            throw new IllegalArgumentException("허용되지 않는 테이블: " + table);
        }
        return switch (audience) {
            case ADMIN -> ADMIN_PROJECTIONS.get(table);
            case USER -> {
                if (userId == null || userId.isBlank()) {
                    throw new AiAuthRequiredException();
                }
                String scope = USER_SCOPES.get(table);
                yield scope != null ? scope.replace(USER_ID, sqlString(userId)) : publicRead(table);
            }
            case PUBLIC -> {
                if (USER_SCOPES.containsKey(table) && !PUBLIC_PROJECTIONS.containsKey(table)) {
                    throw new AiAuthRequiredException();
                }
                yield publicRead(table);
            }
        };
    }

    private static String publicRead(String table) {
        if (OPEN_TABLES.contains(table)) {
            return null;
        }
        String projection = PUBLIC_PROJECTIONS.get(table);
        if (projection == null) {
            throw new IllegalArgumentException("허용되지 않는 테이블: " + table);
        }
        return projection;
    }

    /** A MySQL string literal for {@code value}, with quotes and backslashes escaped. */
    static String sqlString(String value) {
        return "'" + value.replace("\\", "\\\\").replace("'", "''") + "'";
    }
}
