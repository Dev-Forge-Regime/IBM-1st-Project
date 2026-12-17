package org.myweb.uniplace.domain.billing.application;

import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.myweb.uniplace.domain.billing.domain.entity.MonthlyCharge;
import org.myweb.uniplace.domain.billing.repository.MonthlyChargeRepository;
import org.myweb.uniplace.domain.contract.domain.entity.Contract;
import org.myweb.uniplace.domain.contract.domain.enums.ContractStatus;
import org.myweb.uniplace.domain.contract.repository.ContractRepository;
import org.myweb.uniplace.domain.notification.application.NotificationFactory;
import org.myweb.uniplace.domain.notification.domain.enums.TargetType;
import org.myweb.uniplace.domain.notification.repository.NotificationRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Slf4j
@Component
@RequiredArgsConstructor
public class BillingOverdueScheduler {

    private static final int PAGE_SIZE = 200;
    private final MonthlyChargeRepository charges;
    private final ContractRepository contracts;
    private final NotificationFactory factory;
    private final NotificationRepository notifications;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final Clock bookingClock;

    @Scheduled(cron = "${billing.notice-cron:0 0 0 * * *}", zone = "Asia/Seoul")
    public void checkOverdueAndNotify() {
        LocalDate today = LocalDate.now(bookingClock);
        LocalDate reminder = today.plusDays(3);
        // A tenant need not open the billing page. Never backfill historical debt from this job.
        prepareInvoices(today);
        prepareInvoices(reminder);
        String through = YearMonth.from(reminder).toString();
        int after = 0;
        List<Integer> ids;
        do {
            // Fetch IDs only. Payment approval may complete before we lock the individual charge.
            ids = charges.findNoticeCandidates(after, through, MonthlyCharge.RENT_TYPES, PageRequest.of(0, PAGE_SIZE));
            for (Integer id : ids) {
                try {
                    transactions.executeWithoutResult(tx -> checkCharge(id, today));
                } catch (RuntimeException failure) {
                    log.error("Rent notice failed for charge {}", id, failure);
                }
                after = id;
            }
        } while (ids.size() == PAGE_SIZE);
    }

    private void prepareInvoices(LocalDate due) {
        int day = due.getDayOfMonth();
        int lastDay = day == due.lengthOfMonth() ? 31 : day;
        YearMonth month = YearMonth.from(due);
        int after = 0;
        List<Integer> ids;
        do {
            ids = contracts.findMissingRentInvoices(after, RentSchedule.BILLABLE, Contract.RentType.monthly_rent,
                    due, day, lastDay, month.toString(), MonthlyCharge.RENT_TYPES, PageRequest.of(0, PAGE_SIZE));
            for (Integer id : ids) {
                try {
                    transactions.executeWithoutResult(tx -> prepareInvoice(id, due));
                } catch (RuntimeException failure) {
                    log.error("Rent invoice failed for contract {} due {}", id, due, failure);
                }
                after = id;
            }
        } while (ids.size() == PAGE_SIZE);
    }

    void prepareInvoice(Integer id, LocalDate due) {
        var contract = contracts.lockForBilling(id).orElse(null);
        if (contract == null) return;
        var charge = RentSchedule.invoiceFor(contract, YearMonth.from(due));
        if (charge == null || !due.equals(charge.rentDueDate(contract.getPaymentDay()))) return;
        if (!charges.existsForMonth(id, charge.getBillingDt(), charge.getChargeType())) {
            charges.save(charge);
        }
    }

    void checkCharge(Integer id, LocalDate today) {
        var charge = charges.findForPaymentUpdate(id).orElse(null);
        if (charge == null || !MonthlyCharge.ST_UNPAID.equalsIgnoreCase(charge.getChargeSt())
                || charge.getPaymentId() != null) return;
        var contract = contracts.findById(charge.getContractId()).orElse(null);
        if (contract == null || contract.getUser() == null || contract.getContractSt() == ContractStatus.cancelled
                || contract.getContractSt() == ContractStatus.requested) return;

        LocalDate due = charge.rentDueDate(contract.getPaymentDay());
        if (!RentSchedule.covers(contract, due) || charge.getPrice().signum() <= 0
                || (today.isBefore(due) && !today.plusDays(3).equals(due))) return;
        if (charges.hasDuplicateRentMonth(List.of(id), MonthlyCharge.RENT_TYPES)) return;
        String month = charge.getBillingDt().replace("-", "년 ") + "월";
        String code;
        String message;
        if (today.isAfter(due)) {
            charge.markOverdue();
            code = "BILL_OVERDUE";
            message = month + " 월세가 연체되었습니다. 청구 내역과 납부 기한을 확인해 주세요.";
        } else if (today.equals(due)) {
            code = "BILL_DUE_TODAY";
            message = "오늘은 " + month + " 월세 납부일입니다.";
        } else {
            code = "BILL_REMINDER";
            message = month + " 월세 납부일이 3일 남았습니다.";
        }

        // The charge lock serializes both workers. Record delivery in the same transaction as the inbox row.
        if (Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists(select 1 from rent_notice_receipt where charge_id=? and due_date=? and code=?)
                """, Boolean.class, id, due, code))) return;
        jdbc.update("insert into rent_notice_receipt (charge_id, due_date, code) values (?, ?, ?)", id, due, code);
        String path = "/me?tab=myroom&sub=rent-payment&contractId=" + charge.getContractId() + "&chargeId=" + id;
        notifications.save(factory.create(contract.getUser().getUserId(), code, message, null, TargetType.payment, id, path));
    }
}
