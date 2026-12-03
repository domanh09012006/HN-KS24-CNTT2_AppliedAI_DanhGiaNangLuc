package vn.rikkei.helpdesk.ticket;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.rikkei.helpdesk.common.BadRequestException;
import vn.rikkei.helpdesk.common.BusinessException;
import vn.rikkei.helpdesk.common.PageResponse;
import vn.rikkei.helpdesk.common.ResourceNotFoundException;

@Service
@Transactional
public class TicketService {

    /** Các bước chuyển trạng thái được phép: chặn chuyển thẳng OPEN -> CLOSED. */
    static final Map<String, List<String>> CHUYEN = Map.of(
            "OPEN", List.of("IN_PROGRESS"),
            "IN_PROGRESS", List.of("RESOLVED"),
            "RESOLVED", List.of("CLOSED", "IN_PROGRESS"),
            "CLOSED", List.of());

    /** Số giờ SLA tối đa được phép mở theo mức ưu tiên. */
    static final Map<String, Integer> SLA_HOURS = Map.of(
            "URGENT", 4,
            "HIGH", 24,
            "MEDIUM", 72,
            "LOW", 168);

    private static final List<String> STATUSES = List.of("OPEN", "IN_PROGRESS", "RESOLVED", "CLOSED");
    private static final List<String> PRIORITIES = List.of("LOW", "MEDIUM", "HIGH", "URGENT");

    private final TicketRepository ticketRepository;

    public TicketService(TicketRepository ticketRepository) {
        this.ticketRepository = ticketRepository;
    }

    @Transactional(readOnly = true)
    public PageResponse<TicketResponse> search(String status, String priority, int page, int size) {
        if (page < 0 || size < 1 || size > 50) {
            throw new BadRequestException("page phải >= 0, size từ 1 đến 50");
        }
        // Chuẩn hóa chuỗi rỗng thành null để URL ?status=&priority= không bị lọc sai
        String cleanStatus = (status == null || status.isBlank()) ? null : status.trim().toUpperCase();
        String cleanPriority = (priority == null || priority.isBlank()) ? null : priority.trim().toUpperCase();
        // Sắp xếp mới nhất trước: createdAt giảm dần, nếu bằng nhau thì id giảm dần
        PageRequest p = PageRequest.of(page, size, Sort.by("createdAt").descending().and(Sort.by("id").descending()));
        return PageResponse.from(ticketRepository.search(cleanStatus, cleanPriority, p).map(TicketResponse::from));
    }

    @Transactional(readOnly = true)
    public TicketResponse getById(Long id) {
        return TicketResponse.from(tim(id));
    }

    public TicketResponse create(CreateTicketRequest req) {
        Ticket t = new Ticket();
        t.setCustomerEmail(req.customerEmail().trim().toLowerCase());
        t.setSubject(req.subject().trim());
        t.setBody(req.body().trim());
        t.setPriority(req.priority() == null ? "MEDIUM" : req.priority());
        t.setStatus("OPEN");
        t.setCreatedAt(LocalDateTime.now().withNano(0));
        return TicketResponse.from(ticketRepository.save(t));
    }

    public TicketResponse changeStatus(Long id, String moi) {
        Ticket t = tim(id);
        List<String> allowed = CHUYEN.getOrDefault(t.getStatus(), List.of());
        if (!allowed.contains(moi)) {
            throw new BusinessException(HttpStatus.CONFLICT, "INVALID_TRANSITION",
                    "Không chuyển được từ " + t.getStatus() + " sang " + moi);
        }
        t.setStatus(moi);
        // Ghi thời gian hoàn thành khi chuyển sang RESOLVED; xóa về null khi mở lại IN_PROGRESS
        if (moi.equals("RESOLVED")) {
            t.setResolvedAt(LocalDateTime.now().withNano(0));
        }
        if (moi.equals("IN_PROGRESS")) {
            t.setResolvedAt(null);
        }
        return TicketResponse.from(t);
    }

    public TicketResponse assign(Long id, String assignee) {
        Ticket t = tim(id);
        // Chỉ cho phép phân công khi ticket đang OPEN hoặc IN_PROGRESS
        if ("RESOLVED".equals(t.getStatus()) || "CLOSED".equals(t.getStatus())) {
            throw new BusinessException(HttpStatus.CONFLICT, "INVALID_STATE",
                    "Không thể phân công yêu cầu ở trạng thái " + t.getStatus());
        }
        t.setAssignee(assignee.trim().toLowerCase());
        // Ticket đang OPEN tự chuyển sang IN_PROGRESS; đang IN_PROGRESS thì giữ nguyên trạng thái
        if ("OPEN".equals(t.getStatus())) {
            t.setStatus("IN_PROGRESS");
        }
        return TicketResponse.from(t);
    }

    @Transactional(readOnly = true)
    public List<SlaBreachResponse> getSlaBreaches() {
        LocalDateTime now = LocalDateTime.now();
        List<Ticket> activeTickets = ticketRepository.findByStatusIn(List.of("OPEN", "IN_PROGRESS"));
        List<SlaBreachResponse> result = new ArrayList<>();
        for (Ticket t : activeTickets) {
            Integer slaHours = SLA_HOURS.get(t.getPriority());
            if (slaHours == null || t.getCreatedAt() == null) {
                continue;
            }
            // ChronoUnit.HOURS.between tự động làm tròn xuống thành số giờ nguyên
            long hoursOpen = Math.max(0L, ChronoUnit.HOURS.between(t.getCreatedAt(), now));
            if (hoursOpen > slaHours) {
                result.add(new SlaBreachResponse(
                        t.getId(),
                        t.getSubject(),
                        t.getPriority(),
                        t.getStatus(),
                        t.getCreatedAt(),
                        hoursOpen,
                        slaHours));
            }
        }
        // Sắp xếp theo mức trễ (hoursOpen - slaHours) giảm dần, bằng nhau thì id tăng dần
        result.sort(Comparator
                .comparingLong((SlaBreachResponse item) -> item.hoursOpen() - item.slaHours()).reversed()
                .thenComparingLong(SlaBreachResponse::id));
        return result;
    }

    @Transactional(readOnly = true)
    public TicketStatsResponse getStats() {
        // Khởi tạo đủ 4 trạng thái và 4 mức ưu tiên với giá trị 0
        Map<String, Long> byStatus = new LinkedHashMap<>();
        for (String status : STATUSES) {
            byStatus.put(status, 0L);
        }
        Map<String, Long> byPriority = new LinkedHashMap<>();
        for (String priority : PRIORITIES) {
            byPriority.put(priority, 0L);
        }

        List<Ticket> allTickets = ticketRepository.findAll();
        for (Ticket t : allTickets) {
            if (byStatus.containsKey(t.getStatus())) {
                byStatus.put(t.getStatus(), byStatus.get(t.getStatus()) + 1);
            }
            if (byPriority.containsKey(t.getPriority())) {
                byPriority.put(t.getPriority(), byPriority.get(t.getPriority()) + 1);
            }
        }
        return new TicketStatsResponse(allTickets.size(), byStatus, byPriority);
    }

    Ticket tim(Long id) {
        return ticketRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy yêu cầu hỗ trợ id=" + id));
    }
}
