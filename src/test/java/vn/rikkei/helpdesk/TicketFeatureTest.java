package vn.rikkei.helpdesk;

import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDateTime;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;
import vn.rikkei.helpdesk.ticket.Ticket;
import vn.rikkei.helpdesk.ticket.TicketRepository;

/**
 * Kiểm thử các tính năng mới ở Giai đoạn 2 (Mục 4.2): phân công, SLA, thống kê.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class TicketFeatureTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private TicketRepository ticketRepository;

    @Test
    void assignOpenVaInProgressLuuEmailChuThuong() throws Exception {
        long id = taoTicket("Ho tro tai khoan", "HIGH");

        // Ticket OPEN -> chuyển sang IN_PROGRESS và lưu email chữ thường
        mvc.perform(post("/api/tickets/" + id + "/assign")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"assignee\":\"CS5@HelpDesk.VN\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id))
                .andExpect(jsonPath("$.status").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.assignee").value("cs5@helpdesk.vn"));

        // Ticket đang IN_PROGRESS -> giữ nguyên trạng thái, đổi người phụ trách
        mvc.perform(post("/api/tickets/" + id + "/assign")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"assignee\":\"CS6@HelpDesk.VN\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.assignee").value("cs6@helpdesk.vn"));
    }

    @Test
    void assignLoiValidationNotFoundVaInvalidState() throws Exception {
        // Thiếu hoặc sai định dạng email -> 400 VALIDATION_FAILED
        mvc.perform(post("/api/tickets/1/assign")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"assignee\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.details[0].field").value("assignee"));

        mvc.perform(post("/api/tickets/1/assign")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"assignee\":\"khong-phai-email\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"));

        // Không tìm thấy ticket -> 404 NOT_FOUND
        mvc.perform(post("/api/tickets/999999/assign")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"assignee\":\"cs5@helpdesk.vn\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("NOT_FOUND"));

        // Ticket RESOLVED hoặc CLOSED -> 409 INVALID_STATE
        long id = taoTicket("Ticket da xu ly", "MEDIUM");
        mvc.perform(patch("/api/tickets/" + id + "/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"IN_PROGRESS\"}"))
                .andExpect(status().isOk());
        mvc.perform(patch("/api/tickets/" + id + "/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"RESOLVED\"}"))
                .andExpect(status().isOk());

        mvc.perform(post("/api/tickets/" + id + "/assign")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"assignee\":\"cs5@helpdesk.vn\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.error").value("INVALID_STATE"));

        mvc.perform(patch("/api/tickets/" + id + "/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"CLOSED\"}"))
                .andExpect(status().isOk());

        mvc.perform(post("/api/tickets/" + id + "/assign")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"assignee\":\"cs5@helpdesk.vn\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("INVALID_STATE"));
    }

    @Test
    void slaBreachesTrenDuLieuMauVaQuyTacBienSapXep() throws Exception {
        // Kiểm tra trên dữ liệu mẫu data.sql: chỉ id 1 (HIGH, 30h > 24h) và id 2 (URGENT, 6h > 4h) trễ SLA
        mvc.perform(get("/api/tickets/sla-breaches"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].id").value(1))
                .andExpect(jsonPath("$[0].slaHours").value(24))
                .andExpect(jsonPath("$[0].hoursOpen").value(30))
                .andExpect(jsonPath("$[1].id").value(2))
                .andExpect(jsonPath("$[1].slaHours").value(4))
                .andExpect(jsonPath("$[1].hoursOpen").value(6));

        // Kiểm tra thêm trường hợp biên (hoursOpen == slaHours không trễ) và bằng mức trễ thì id tăng dần
        ticketRepository.deleteAll();
        LocalDateTime now = LocalDateTime.now().withNano(0);

        // URGENT 4h30m -> hoursOpen = 4 (bằng slaHours = 4 -> không tính trễ)
        luuTicket("Bien khong tre", "URGENT", "OPEN", now.minusHours(4).minusMinutes(30));
        // HIGH 27h -> trễ 27 - 24 = 3h (id nhỏ hơn)
        Ticket highTie = luuTicket("Tre 3h id nho", "HIGH", "OPEN", now.minusHours(27).minusMinutes(10));
        // URGENT 7h -> trễ 7 - 4 = 3h (id lớn hơn)
        Ticket urgentTie = luuTicket("Tre 3h id lon", "URGENT", "IN_PROGRESS", now.minusHours(7).minusMinutes(5));
        // LOW 175h -> trễ 175 - 168 = 7h (trễ nhiều nhất -> lên đầu)
        Ticket lowMostOverdue = luuTicket("Tre 7h nhieu nhat", "LOW", "OPEN", now.minusHours(175));
        // MEDIUM 100h nhưng RESOLVED -> bị loại
        luuTicket("Da xong khong tinh", "MEDIUM", "RESOLVED", now.minusHours(100));

        MvcResult res = mvc.perform(get("/api/tickets/sla-breaches"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(3)))
                .andReturn();

        JsonNode arr = objectMapper.readTree(res.getResponse().getContentAsString());
        assertEquals(lowMostOverdue.getId(), arr.get(0).path("id").asLong());
        assertEquals(175, arr.get(0).path("hoursOpen").asLong());
        assertEquals(168, arr.get(0).path("slaHours").asInt());

        assertEquals(highTie.getId(), arr.get(1).path("id").asLong());
        assertEquals(urgentTie.getId(), arr.get(2).path("id").asLong());
    }

    @Test
    void statsTraDungTongVaDu4KhoaKeCaKhiBang0() throws Exception {
        // Kiểm tra trên dữ liệu mẫu data.sql
        mvc.perform(get("/api/tickets/stats"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(4))
                .andExpect(jsonPath("$.byStatus.OPEN").value(2))
                .andExpect(jsonPath("$.byStatus.IN_PROGRESS").value(1))
                .andExpect(jsonPath("$.byStatus.RESOLVED").value(1))
                .andExpect(jsonPath("$.byStatus.CLOSED").value(0))
                .andExpect(jsonPath("$.byPriority.LOW").value(1))
                .andExpect(jsonPath("$.byPriority.MEDIUM").value(1))
                .andExpect(jsonPath("$.byPriority.HIGH").value(1))
                .andExpect(jsonPath("$.byPriority.URGENT").value(1));

        // Khi CSDL trống vẫn phải trả đủ 4 khóa cho mỗi nhóm với giá trị 0
        ticketRepository.deleteAll();
        mvc.perform(get("/api/tickets/stats"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0))
                .andExpect(jsonPath("$.byStatus.OPEN").value(0))
                .andExpect(jsonPath("$.byStatus.IN_PROGRESS").value(0))
                .andExpect(jsonPath("$.byStatus.RESOLVED").value(0))
                .andExpect(jsonPath("$.byStatus.CLOSED").value(0))
                .andExpect(jsonPath("$.byPriority.LOW").value(0))
                .andExpect(jsonPath("$.byPriority.MEDIUM").value(0))
                .andExpect(jsonPath("$.byPriority.HIGH").value(0))
                .andExpect(jsonPath("$.byPriority.URGENT").value(0));
    }

    private long taoTicket(String subject, String priority) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "customerEmail", "khach@example.com",
                "subject", subject,
                "body", "Mo ta van de",
                "priority", priority));
        MvcResult res = mvc.perform(post("/api/tickets")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).path("id").asLong();
    }

    private Ticket luuTicket(String subject, String priority, String status, LocalDateTime createdAt) {
        Ticket t = new Ticket();
        t.setCustomerEmail("khach@example.com");
        t.setSubject(subject);
        t.setBody("Noi dung");
        t.setPriority(priority);
        t.setStatus(status);
        t.setCreatedAt(createdAt);
        return ticketRepository.save(t);
    }
}
