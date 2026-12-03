package vn.rikkei.helpdesk;

import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDateTime;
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
 * Kiểm thử xác minh 3 lỗi B1, B2, B3 ở Giai đoạn 1 (Mục 4.1).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class TicketBugFixTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private TicketRepository ticketRepository;

    @Test
    void b1DanhSachMoiNhatTruocVaIdGiamDanKhiCungThoiGian() throws Exception {
        LocalDateTime sameTime = LocalDateTime.now().plusHours(1).withNano(0);
        Ticket first = new Ticket();
        first.setCustomerEmail("user1@example.com");
        first.setSubject("Ticket cu hon cung gio");
        first.setBody("Noi dung 1");
        first.setPriority("LOW");
        first.setStatus("OPEN");
        first.setCreatedAt(sameTime);
        first = ticketRepository.save(first);

        Ticket second = new Ticket();
        second.setCustomerEmail("user2@example.com");
        second.setSubject("Ticket moi hon cung gio");
        second.setBody("Noi dung 2");
        second.setPriority("LOW");
        second.setStatus("OPEN");
        second.setCreatedAt(sameTime);
        second = ticketRepository.save(second);

        MvcResult result = mvc.perform(get("/api/tickets")
                        .param("status", "")
                        .param("priority", "")
                        .param("page", "0")
                        .param("size", "20"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(greaterThanOrEqualTo(2)))
                .andReturn();

        JsonNode content = objectMapper.readTree(result.getResponse().getContentAsString()).path("content");
        // Hai ticket có cùng createdAt mới nhất: id lớn hơn phải đứng trước
        assertEquals(second.getId(), content.get(0).path("id").asLong());
        assertEquals(first.getId(), content.get(1).path("id").asLong());

        // Toàn bộ danh sách phải giảm dần theo createdAt, nếu bằng nhau thì giảm dần theo id
        for (int i = 0; i < content.size() - 1; i++) {
            LocalDateTime currentTime = LocalDateTime.parse(content.get(i).path("createdAt").asText());
            LocalDateTime nextTime = LocalDateTime.parse(content.get(i + 1).path("createdAt").asText());
            long currentId = content.get(i).path("id").asLong();
            long nextId = content.get(i + 1).path("id").asLong();
            assertTrue(!currentTime.isBefore(nextTime), "createdAt phải sắp xếp giảm dần");
            if (currentTime.equals(nextTime)) {
                assertTrue(currentId > nextId, "Nếu createdAt bằng nhau thì id phải giảm dần");
            }
        }
    }

    @Test
    void b2ChanOpenSangClosedVaChoPhepCacBuocHopLe() throws Exception {
        long ticketId = taoTicketMoi("Kiem tra chuyen trang thai");

        // B2: Không cho phép OPEN -> CLOSED và OPEN -> RESOLVED
        mvc.perform(patch("/api/tickets/" + ticketId + "/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"CLOSED\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.error").value("INVALID_TRANSITION"));

        mvc.perform(patch("/api/tickets/" + ticketId + "/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"RESOLVED\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("INVALID_TRANSITION"));

        // Các bước hợp lệ: OPEN -> IN_PROGRESS -> RESOLVED -> IN_PROGRESS -> RESOLVED -> CLOSED
        mvc.perform(patch("/api/tickets/" + ticketId + "/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"IN_PROGRESS\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("IN_PROGRESS"));

        mvc.perform(patch("/api/tickets/" + ticketId + "/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"RESOLVED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RESOLVED"));

        mvc.perform(patch("/api/tickets/" + ticketId + "/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"IN_PROGRESS\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("IN_PROGRESS"));

        mvc.perform(patch("/api/tickets/" + ticketId + "/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"RESOLVED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RESOLVED"));

        mvc.perform(patch("/api/tickets/" + ticketId + "/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"CLOSED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CLOSED"));

        // Từ CLOSED không được chuyển sang trạng thái khác
        mvc.perform(patch("/api/tickets/" + ticketId + "/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"IN_PROGRESS\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("INVALID_TRANSITION"));
    }

    @Test
    void b3GhiVaXoaResolvedAtDungQuyTac() throws Exception {
        long ticketId = taoTicketMoi("Kiem tra resolvedAt");

        mvc.perform(patch("/api/tickets/" + ticketId + "/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"IN_PROGRESS\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.resolvedAt").value(nullValue()));

        // Chuyển sang RESOLVED phải ghi resolvedAt
        MvcResult resolvedRes = mvc.perform(patch("/api/tickets/" + ticketId + "/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"RESOLVED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.resolvedAt").value(notNullValue()))
                .andReturn();
        String resolvedAtText = objectMapper.readTree(resolvedRes.getResponse().getContentAsString())
                .path("resolvedAt").asText();

        // Đóng lại không làm mất resolvedAt
        mvc.perform(patch("/api/tickets/" + ticketId + "/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"CLOSED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.resolvedAt").value(resolvedAtText));

        // Tạo ticket khác để kiểm tra mở lại RESOLVED -> IN_PROGRESS đặt resolvedAt = null
        long reopenId = taoTicketMoi("Kiem tra mo lai");
        mvc.perform(patch("/api/tickets/" + reopenId + "/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"IN_PROGRESS\"}"))
                .andExpect(status().isOk());

        mvc.perform(patch("/api/tickets/" + reopenId + "/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"RESOLVED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.resolvedAt").value(notNullValue()));

        mvc.perform(patch("/api/tickets/" + reopenId + "/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"IN_PROGRESS\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.resolvedAt").value(nullValue()));
    }

    private long taoTicketMoi(String subject) throws Exception {
        String body = objectMapper.writeValueAsString(java.util.Map.of(
                "customerEmail", "khach@example.com",
                "subject", subject,
                "body", "Chi tiet yeu cau ho tro",
                "priority", "MEDIUM"));
        MvcResult created = mvc.perform(post("/api/tickets")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(created.getResponse().getContentAsString()).path("id").asLong();
    }
}
